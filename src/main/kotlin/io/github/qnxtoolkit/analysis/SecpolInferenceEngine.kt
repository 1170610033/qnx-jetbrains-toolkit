package io.github.qnxtoolkit.analysis

import java.io.File

enum class CapabilityStatus {
    VERIFIED,      // Directly required by C/C++ syscall or runtime secpolgenerate log
    LIB_IMPLICIT,  // Implicitly required by QNX library (libslog2, libio-sock, libc) — preserved!
    MISSING,       // Required by C/C++ or runtime log, missing from .secpol (EPERM risk)
    REVIEW         // Granted in .secpol, unseen in static scan — human review required
}

data class InferredRequirement(
    val kind: String, // "ABILITY", "PATH", or "LINK"
    val target: String, // e.g., "PROCMGR_AID_PRIORITY", "/dev/slog2", or "slogger2_t"
    val syscall: String,
    val filePath: String,
    val line: Int,
    val rationale: String,
    val libraryImplicit: Boolean = false
)

data class CapabilityAuditItem(
    val kind: String, // "ABILITY", "PATH", "LINK"
    val target: String,
    val status: CapabilityStatus,
    val sourceFile: String?,
    val sourceLine: Int,
    val detail: String
)

data class CrossArtifactAuditResult(
    val inferredRequirements: List<InferredRequirement>,
    val declaredTypes: Map<String, String>, // typeName -> secpol filePath
    val grantedAbilities: Map<String, Set<String>>, // typeName -> abilities
    val grantedPaths: Map<String, Set<String>>, // typeName -> paths
    val grantedLinks: Map<String, Set<String>>, // typeName -> linked target types (allow_link)
    val buildTypeBindings: Map<String, Pair<String, Int>>, // typeName -> (buildFile, line)
    val items: List<CapabilityAuditItem>,
    val diagnostics: List<QnxDiagnostic>,
    val generatedSecpol: String,
    val runtimeLogImported: Boolean = false
)

/**
 * Cross-artifact QNX 8.0 Security Policy (secpol) static + runtime (secpolgenerate) auditor.
 * - Parses type, allow self:ability, allow_attach, and allow_link statements.
 * - Distinguishes direct C syscalls (VERIFIED) from QNX library-implicit requirements
 *   (LIB_IMPLICIT: libslog2 -> /dev/slog2 + slogger2_t, libio-sock -> /dev/socket, libc -> /dev/shmem)
 *   so library-implicit rules are NEVER falsely flagged as UNUSED or deleted.
 * - Supports importing real QNX `secpolgenerate` output to merge runtime-verified capabilities.
 */
object SecpolInferenceEngine {
    private data class SyscallRule(
        val pattern: Regex,
        val kind: String,
        val target: String,
        val syscallName: String,
        val rationale: String,
        val libraryImplicit: Boolean = false
    )

    private val SYSCALL_RULES = listOf(
        SyscallRule(Regex("""\b(sched_setscheduler|pthread_setschedparam|pthread_setschedprio|setprio)\s*\("""), "ABILITY", "priority", "sched_setscheduler", "Setting real-time SCHED_FIFO/SCHED_RR priorities"),
        SyscallRule(Regex("""\bThreadCtl\s*\([^)]*_NTO_TCTL_IO"""), "ABILITY", "io", "ThreadCtl(_NTO_TCTL_IO)", "Requesting hardware I/O port privilege"),
        SyscallRule(Regex("""\bmmap_device_memory\s*\("""), "ABILITY", "mem_phys", "mmap_device_memory", "Mapping physical MMIO device memory"),
        SyscallRule(Regex("""\bmmap_device_io\s*\("""), "ABILITY", "io", "mmap_device_io", "Mapping device I/O registers"),
        SyscallRule(Regex("""\b(InterruptAttach|InterruptAttachEvent)\s*\("""), "ABILITY", "interrupt", "InterruptAttach", "Attaching hardware interrupt handler/event"),
        SyscallRule(Regex("""\b(resmgr_attach|name_attach)\s*\("""), "ABILITY", "pathspace", "resmgr_attach/name_attach", "Registering a pathname in QNX namespace"),
        SyscallRule(Regex("""\bsetrlimit\s*\("""), "ABILITY", "rlimit", "setrlimit", "Modifying process resource limits"),
        SyscallRule(Regex("""\bclock_settime\s*\("""), "ABILITY", "clockset", "clock_settime", "Modifying system real-time clock"),
        SyscallRule(Regex("""\bmlockall\s*\("""), "ABILITY", "mem_lock", "mlockall", "Locking real-time pages in physical RAM"),
        SyscallRule(Regex("""\bprocmgr_daemon\s*\("""), "ABILITY", "session", "procmgr_daemon", "Detaching into a new daemon session"),
        SyscallRule(Regex("""\b(setuid|seteuid|setgid)\s*\("""), "ABILITY", "setuid", "setuid/setgid", "Changing process UID/GID"),
        SyscallRule(Regex("""\bTraceEvent\s*\("""), "ABILITY", "trace", "TraceEvent", "Emitting or controlling QNX kernel trace events"),
        // Direct & Library-Implicit QNX resource paths & IPC channels
        SyscallRule(Regex("""\b(slog2_register|slog2c|slog2f)\s*\("""), "PATH", "/dev/slog2", "slog2_register/slog2f", "Writing structured logs to slogger2 via libslog2"),
        SyscallRule(Regex("""#include\s*<sys/slog2\.h>"""), "PATH", "/dev/slog2", "#include <sys/slog2.h>", "libslog2 implicitly connects to /dev/slog2", libraryImplicit = true),
        SyscallRule(Regex("""(#include\s*<sys/slog2\.h>|\bslog2_(register|set_default_buffer)\b|\bslog2[cf]\s*\()"""), "LINK", "slogger2_t", "libslog2 -> slogger2_t", "libslog2 implicitly sends IPC messages to slogger2_t", libraryImplicit = true),
        SyscallRule(Regex("""\bsocket\s*\(\s*AF_INET"""), "PATH", "/dev/socket", "socket(AF_INET)", "Opening IPv4/IPv6 sockets via libio-sock"),
        SyscallRule(Regex("""#include\s*<sys/socket\.h>"""), "PATH", "/dev/socket", "#include <sys/socket.h>", "libio-sock implicitly connects to /dev/socket", libraryImplicit = true),
        SyscallRule(Regex("""\bshm_open\s*\("""), "PATH", "/dev/shmem", "shm_open", "Accessing QNX POSIX shared memory via libc")
    )

    private val ON_TYPE_REGEX = Regex("""\bon\s+[^#\n]*?-T\s+([a-zA-Z_][a-zA-Z0-9_]*)""")
    private val TYPE_DECL_REGEX = Regex("""^\s*type\s+([a-zA-Z_][a-zA-Z0-9_]*)\s*;""")
    private val ALLOW_ABILITY_BLOCK = Regex("""allow\s+([a-zA-Z_][a-zA-Z0-9_]*)\s+self\s*:\s*ability\s*\{([^}]*)\}""", RegexOption.DOT_MATCHES_ALL)
    private val ALLOW_ATTACH_BLOCK = Regex("""allow_attach\s+([a-zA-Z_][a-zA-Z0-9_]*)\s*\{([^}]*)\}""", RegexOption.DOT_MATCHES_ALL)
    private val ALLOW_ATTACH_SINGLE = Regex("""allow_attach\s+([a-zA-Z_][a-zA-Z0-9_]*)\s+(/[a-zA-Z0-9_./-]+)\s*;""")
    private val ALLOW_LINK_STMT = Regex("""allow_link\s+([a-zA-Z_][a-zA-Z0-9_]*)\s+([a-zA-Z_][a-zA-Z0-9_]*)\s*;""")
    private val ALLOW_CHANNEL_STMT = Regex("""allow\s+([a-zA-Z_][a-zA-Z0-9_]*)\s+([a-zA-Z_][a-zA-Z0-9_]*)\s*:\s*channel\s+connect\s*;""")

    private fun normalizeAbility(raw: String): String =
        raw.trim().substringBefore(':').removePrefix("PROCMGR_AID_").lowercase()

    fun inferFromCSource(code: String, filePath: String): List<InferredRequirement> {
        val byKey = linkedMapOf<String, InferredRequirement>()
        val lines = code.split("\n")
        for ((idx, rawLine) in lines.withIndex()) {
            val clean = rawLine.substringBefore("//")
            for (rule in SYSCALL_RULES) {
                if (rule.pattern.containsMatchIn(clean)) {
                    val key = "${rule.kind}:${rule.target}"
                    val existing = byKey[key]
                    // Prefer direct syscall match over library-implicit header match
                    if (existing == null || (existing.libraryImplicit && !rule.libraryImplicit)) {
                        byKey[key] = InferredRequirement(
                            kind = rule.kind,
                            target = rule.target,
                            syscall = rule.syscallName,
                            filePath = filePath,
                            line = idx + 1,
                            rationale = rule.rationale,
                            libraryImplicit = rule.libraryImplicit
                        )
                    }
                }
            }
        }
        return byKey.values.toList()
    }

    /**
     * Parses real QNX `secpolgenerate` runtime policy output into requirements for a given type.
     */
    fun parseSecpolGenerateOutput(text: String, sourcePath: String = "secpolgenerate.out"): List<InferredRequirement> {
        val reqs = mutableListOf<InferredRequirement>()
        val stripped = text.lines().joinToString("\n") { it.substringBefore('#') }
        for (m in ALLOW_ABILITY_BLOCK.findAll(stripped)) {
            for (ab in Regex("""[a-zA-Z_][a-zA-Z0-9_:-]*""").findAll(m.groupValues[2])) {
                val norm = normalizeAbility(ab.value)
                if (norm.isNotEmpty()) {
                    reqs += InferredRequirement("ABILITY", norm, "secpolgenerate (runtime)", sourcePath, 1, "Observed at runtime by QNX secpolgenerate")
                }
            }
        }
        for (m in ALLOW_ATTACH_BLOCK.findAll(stripped)) {
            for (p in Regex("""/[a-zA-Z0-9_./-]+""").findAll(m.groupValues[2])) {
                reqs += InferredRequirement("PATH", p.value, "secpolgenerate (runtime)", sourcePath, 1, "Observed at runtime by QNX secpolgenerate")
            }
        }
        for (m in ALLOW_ATTACH_SINGLE.findAll(stripped)) {
            reqs += InferredRequirement("PATH", m.groupValues[2], "secpolgenerate (runtime)", sourcePath, 1, "Observed at runtime by QNX secpolgenerate")
        }
        for (m in ALLOW_LINK_STMT.findAll(stripped)) {
            reqs += InferredRequirement("LINK", m.groupValues[2], "secpolgenerate (runtime)", sourcePath, 1, "IPC link observed at runtime by QNX secpolgenerate")
        }
        for (m in ALLOW_CHANNEL_STMT.findAll(stripped)) {
            reqs += InferredRequirement("LINK", m.groupValues[2], "secpolgenerate (runtime)", sourcePath, 1, "IPC channel observed at runtime by QNX secpolgenerate")
        }
        return reqs.distinctBy { "${it.kind}:${it.target}" }
    }

    fun auditWorkspace(
        baseDir: File,
        inMemoryOverrides: Map<String, String> = emptyMap(),
        runtimeSecpolGenerateText: String? = null
    ): CrossArtifactAuditResult {
        val cFiles = mutableListOf<File>()
        val buildFiles = mutableListOf<File>()
        val secpolFiles = mutableListOf<File>()

        baseDir.walkTopDown()
            .onEnter { it.name !in setOf(".git", ".gradle", "build", ".idea", "node_modules", "extracted-ifs") }
            .filter { it.isFile }
            .forEach { f ->
                when (f.extension.lowercase()) {
                    "c", "cpp", "cc", "h", "hpp" -> cFiles += f
                    "build", "bld" -> buildFiles += f
                    "secpol" -> secpolFiles += f
                }
            }

        fun readContent(f: File): String? = inMemoryOverrides[f.absolutePath] ?: runCatching { f.readText() }.getOrNull()

        val allReqsMap = linkedMapOf<String, InferredRequirement>()
        for (cf in cFiles) {
            val text = readContent(cf) ?: continue
            for (r in inferFromCSource(text, cf.absolutePath)) {
                val key = "${r.kind}:${r.target}"
                val prev = allReqsMap[key]
                if (prev == null || (prev.libraryImplicit && !r.libraryImplicit)) {
                    allReqsMap[key] = r
                }
            }
        }

        val hasRuntimeLog = !runtimeSecpolGenerateText.isNullOrBlank()
        if (hasRuntimeLog) {
            for (r in parseSecpolGenerateOutput(runtimeSecpolGenerateText!!)) {
                allReqsMap["${r.kind}:${r.target}"] = r
            }
        }
        val allReqs = allReqsMap.values.toList()

        val declaredTypes = mutableMapOf<String, String>()
        val grantedAbilities = mutableMapOf<String, MutableSet<String>>()
        val grantedPaths = mutableMapOf<String, MutableSet<String>>()
        val grantedLinks = mutableMapOf<String, MutableSet<String>>()

        for (sf in secpolFiles) {
            val text = readContent(sf) ?: continue
            val stripped = text.lines().joinToString("\n") { it.substringBefore('#') }
            for (line in stripped.lines()) {
                val tm = TYPE_DECL_REGEX.find(line)
                if (tm != null) {
                    declaredTypes[tm.groupValues[1]] = sf.absolutePath
                }
            }
            for (m in ALLOW_ABILITY_BLOCK.findAll(stripped)) {
                val t = m.groupValues[1]
                val abilities = Regex("""[a-zA-Z_][a-zA-Z0-9_:-]*""").findAll(m.groupValues[2])
                    .map { normalizeAbility(it.value) }
                    .filter { it.isNotEmpty() }
                    .toSet()
                grantedAbilities.getOrPut(t) { mutableSetOf() }.addAll(abilities)
            }
            for (m in ALLOW_ATTACH_BLOCK.findAll(stripped)) {
                val t = m.groupValues[1]
                val paths = Regex("""/[a-zA-Z0-9_./-]+""").findAll(m.groupValues[2]).map { it.value }.toSet()
                grantedPaths.getOrPut(t) { mutableSetOf() }.addAll(paths)
            }
            for (m in ALLOW_ATTACH_SINGLE.findAll(stripped)) {
                val t = m.groupValues[1]
                grantedPaths.getOrPut(t) { mutableSetOf() }.add(m.groupValues[2])
            }
            for (m in ALLOW_LINK_STMT.findAll(stripped)) {
                val src = m.groupValues[1]
                val dst = m.groupValues[2]
                grantedLinks.getOrPut(src) { mutableSetOf() }.add(dst)
            }
            for (m in ALLOW_CHANNEL_STMT.findAll(stripped)) {
                val src = m.groupValues[1]
                val dst = m.groupValues[2]
                grantedLinks.getOrPut(src) { mutableSetOf() }.add(dst)
            }
        }

        val buildTypeBindings = mutableMapOf<String, Pair<String, Int>>()
        val diagnostics = mutableListOf<QnxDiagnostic>()

        for (bf in buildFiles) {
            val text = readContent(bf) ?: continue
            for ((idx, rawLine) in text.lines().withIndex()) {
                val clean = rawLine.substringBefore('#')
                val m = ON_TYPE_REGEX.find(clean)
                if (m != null) {
                    val t = m.groupValues[1]
                    buildTypeBindings[t] = bf.absolutePath to (idx + 1)
                    if (t !in declaredTypes) {
                        diagnostics += QnxDiagnostic(
                            ruleId = "QNX8-XREF-001",
                            severity = QnxSeverity.ERROR,
                            message = "Buildfile launches service under type '$t' ('on -T $t'), which is NOT declared in any workspace .secpol file.",
                            line = idx + 1,
                            startOffset = 0,
                            endOffset = 0,
                            filePath = bf.absolutePath
                        )
                    }
                }
            }
        }

        val primaryType = buildTypeBindings.keys.firstOrNull() ?: declaredTypes.keys.firstOrNull() ?: "app_service_t"
        val primarySecpolFile = declaredTypes[primaryType] ?: secpolFiles.firstOrNull()?.absolutePath ?: ""
        val actualAbilities = grantedAbilities[primaryType] ?: emptySet()
        val actualPaths = grantedPaths[primaryType] ?: emptySet()
        val actualLinks = grantedLinks[primaryType] ?: emptySet()

        val items = mutableListOf<CapabilityAuditItem>()

        fun processKind(kind: String, actual: Set<String>) {
            val reqsForKind = allReqs.filter { it.kind == kind }.associateBy { it.target }
            val allTargets = (reqsForKind.keys + actual).sorted()
            for (target in allTargets) {
                val req = reqsForKind[target]
                val isGranted = target in actual
                val status = when {
                    req != null && isGranted && req.libraryImplicit -> CapabilityStatus.LIB_IMPLICIT
                    req != null && isGranted -> CapabilityStatus.VERIFIED
                    req != null && !isGranted && !req.libraryImplicit -> CapabilityStatus.MISSING
                    req != null && !isGranted && req.libraryImplicit -> CapabilityStatus.LIB_IMPLICIT
                    else -> CapabilityStatus.REVIEW
                }
                val detail = when (status) {
                    CapabilityStatus.VERIFIED -> "Verified via ${req!!.syscall} (${File(req.filePath).name}:${req.line}) — ${req.rationale}"
                    CapabilityStatus.LIB_IMPLICIT -> "Library-implicit via ${req!!.syscall} — ${req.rationale} (preserved)"
                    CapabilityStatus.MISSING -> "Missing from .secpol: ${req!!.syscall} requires $target (runtime EPERM risk)"
                    CapabilityStatus.REVIEW -> "Granted in .secpol, unseen in static C scan — verify with secpolgenerate before removing"
                }
                items += CapabilityAuditItem(
                    kind = kind,
                    target = target,
                    status = status,
                    sourceFile = req?.filePath ?: primarySecpolFile.ifEmpty { null },
                    sourceLine = req?.line ?: 1,
                    detail = detail
                )

                if (secpolFiles.isNotEmpty()) {
                    when {
                        status == CapabilityStatus.MISSING && kind == "ABILITY" -> {
                            diagnostics += QnxDiagnostic(
                                ruleId = "QNX8-DRIFT-001",
                                severity = QnxSeverity.ERROR,
                                message = "Policy drift (runtime EPERM risk): '${req!!.syscall}' requires '$target', but '$primaryType' does not grant it.",
                                line = req.line,
                                startOffset = 0,
                                endOffset = 0,
                                filePath = req.filePath
                            )
                        }
                        status == CapabilityStatus.MISSING && kind == "PATH" -> {
                            diagnostics += QnxDiagnostic(
                                ruleId = "QNX8-DRIFT-002",
                                severity = QnxSeverity.WARNING,
                                message = "Policy drift: '${req!!.syscall}' accesses '$target', which is missing from allow_attach for '$primaryType'.",
                                line = req.line,
                                startOffset = 0,
                                endOffset = 0,
                                filePath = req.filePath
                            )
                        }
                        status == CapabilityStatus.REVIEW && kind == "ABILITY" -> {
                            diagnostics += QnxDiagnostic(
                                ruleId = "QNX8-DRIFT-003",
                                severity = QnxSeverity.WARNING,
                                message = "Review ability '$target' on '$primaryType': not seen in static C scan (confirm with secpolgenerate before pruning).",
                                line = 1,
                                startOffset = 0,
                                endOffset = 0,
                                filePath = primarySecpolFile
                            )
                        }
                        status == CapabilityStatus.REVIEW && kind == "PATH" -> {
                            diagnostics += QnxDiagnostic(
                                ruleId = "QNX8-DRIFT-004",
                                severity = QnxSeverity.WARNING,
                                message = "Review attach path '$target' on '$primaryType': not seen in static C scan (confirm with secpolgenerate before pruning).",
                                line = 1,
                                startOffset = 0,
                                endOffset = 0,
                                filePath = primarySecpolFile
                            )
                        }
                    }
                }
            }
        }

        processKind("ABILITY", actualAbilities)
        processKind("PATH", actualPaths)
        processKind("LINK", actualLinks)

        val generated = generateMinimalSecpol(primaryType, allReqs, actualLinks)

        return CrossArtifactAuditResult(
            inferredRequirements = allReqs,
            declaredTypes = declaredTypes,
            grantedAbilities = grantedAbilities,
            grantedPaths = grantedPaths,
            grantedLinks = grantedLinks,
            buildTypeBindings = buildTypeBindings,
            items = items,
            diagnostics = diagnostics,
            generatedSecpol = generated,
            runtimeLogImported = hasRuntimeLog
        )
    }

    fun generateMinimalSecpol(
        serviceType: String,
        reqs: List<InferredRequirement>,
        existingLinks: Set<String> = emptySet()
    ): String {
        val abilities = reqs.filter { it.kind == "ABILITY" }.map { it.target }.distinct().sorted()
        val paths = reqs.filter { it.kind == "PATH" }.map { it.target }.distinct().sorted()
        val links = (reqs.filter { it.kind == "LINK" }.map { it.target } + existingLinks).distinct().sorted()
        return buildString {
            appendLine("# QNX 8.0 Minimal Policy (Verified C syscalls + Library-Implicit rules preserved)")
            appendLine("type $serviceType;")
            for (l in links) {
                if (l != serviceType) appendLine("type $l;")
            }
            appendLine()
            if (paths.isNotEmpty()) {
                appendLine("allow_attach $serviceType {")
                for (p in paths) appendLine("    $p")
                appendLine("};")
                appendLine()
            }
            if (abilities.isNotEmpty()) {
                appendLine("allow $serviceType self:ability {")
                for (a in abilities) appendLine("    $a")
                appendLine("};")
                appendLine()
            }
            for (l in links) {
                appendLine("allow $serviceType $l:channel connect;")
            }
        }
    }
}
