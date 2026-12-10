package io.github.qnxtoolkit.analysis

object QnxBuildAnalyzer {
    private val IO_PKT_REGEX = Regex("""\bio-pkt(?:-[a-zA-Z0-9_-]+)?\b""")
    private val SLOGGER_REGEX = Regex("""\bslogger\b""")
    private val SLOGINFO_REGEX = Regex("""\bsloginfo\b""")
    private val WORLD_WRITABLE_REGEX = Regex("""perms\s*=\s*0?777\b""")
    private val ROOT_UID_REGEX = Regex("""\[[^\]]*\buid\s*=\s*0\b[^\]]*\]""")
    private val DAEMON_REGEX = Regex("""^\s*(slogger2|io-sock|devc-[a-zA-Z0-9_-]+|pipe|random|dumper|sshd|qconn)\b(.*)$""")
    private val APS_REGEX = Regex("""\b(aps|SCHED_APS_[A-Z_]+)\b""")

    fun analyze(text: String, filePath: String = ""): List<QnxDiagnostic> {
        val diagnostics = mutableListOf<QnxDiagnostic>()
        val lines = text.split("\n")
        val codeLines = lines.map { it.substringBefore('#') }
        val codeText = codeLines.joinToString("\n")
        val hasSecpolPush = codeText.contains("secpolpush")
        val hasWaitforSlog2 = codeText.contains(Regex("""waitfor\s+/dev/slog2"""))
        val hasWaitforSocket = codeText.contains(Regex("""waitfor\s+/dev/socket"""))

        var offset = 0
        var inScript = false
        var braceDepth = 0

        for ((idx, rawLine) in lines.withIndex()) {
            val lineNum = idx + 1
            val lineStart = offset
            val lineEnd = offset + rawLine.length
            val codeOnly = rawLine.substringBefore('#')
            val trimmed = codeOnly.trim()

            if (trimmed.contains("[+script]") || trimmed.contains(".script")) {
                inScript = true
            }
            if (inScript) {
                braceDepth += codeOnly.count { it == '{' }
                braceDepth -= codeOnly.count { it == '}' }
                if (braceDepth <= 0 && codeOnly.contains('}')) {
                    inScript = false
                    braceDepth = 0
                }
            }

            // QNX8-BF-001: Deprecated io-pkt -> io-sock
            for (match in IO_PKT_REGEX.findAll(codeOnly)) {
                val s = lineStart + match.range.first
                val e = lineStart + match.range.last + 1
                diagnostics += QnxDiagnostic(
                    ruleId = "QNX8-BF-001",
                    severity = QnxSeverity.ERROR,
                    message = "QNX 8.0 removed '${match.value}'. Migrate to the FreeBSD-based 'io-sock' network stack.",
                    line = lineNum,
                    startOffset = s,
                    endOffset = e,
                    filePath = filePath,
                    quickFix = QuickFixSpec("Replace '${match.value}' with 'io-sock'", s, e, "io-sock")
                )
            }

            // QNX8-BF-002: Deprecated slogger -> slogger2
            for (match in SLOGGER_REGEX.findAll(codeOnly)) {
                val s = lineStart + match.range.first
                val e = lineStart + match.range.last + 1
                diagnostics += QnxDiagnostic(
                    ruleId = "QNX8-BF-002",
                    severity = QnxSeverity.ERROR,
                    message = "QNX 8.0 removed legacy 'slogger'. Use 'slogger2' instead.",
                    line = lineNum,
                    startOffset = s,
                    endOffset = e,
                    filePath = filePath,
                    quickFix = QuickFixSpec("Replace 'slogger' with 'slogger2'", s, e, "slogger2")
                )
            }

            // QNX8-BF-002b: Deprecated sloginfo -> slog2info
            for (match in SLOGINFO_REGEX.findAll(codeOnly)) {
                val s = lineStart + match.range.first
                val e = lineStart + match.range.last + 1
                diagnostics += QnxDiagnostic(
                    ruleId = "QNX8-BF-002",
                    severity = QnxSeverity.ERROR,
                    message = "QNX 8.0 removed legacy 'sloginfo'. Use 'slog2info' instead.",
                    line = lineNum,
                    startOffset = s,
                    endOffset = e,
                    filePath = filePath,
                    quickFix = QuickFixSpec("Replace 'sloginfo' with 'slog2info'", s, e, "slog2info")
                )
            }

            // QNX8-BF-003: Blocking foreground daemon in [+script]
            if (inScript && trimmed.isNotEmpty() && !trimmed.startsWith("[")) {
                val dm = DAEMON_REGEX.find(codeOnly)
                if (dm != null && !trimmed.endsWith("&")) {
                    val daemon = dm.groupValues[1]
                    val daemonStart = dm.groups[1]?.range?.first ?: dm.range.first
                    val trimmedEnd = lineStart + codeOnly.trimEnd().length
                    diagnostics += QnxDiagnostic(
                        ruleId = "QNX8-BF-003",
                        severity = QnxSeverity.ERROR,
                        message = "Daemon '$daemon' in [+script] lacks trailing '&' and will block the QNX boot sequence.",
                        line = lineNum,
                        startOffset = lineStart + daemonStart,
                        endOffset = trimmedEnd,
                        filePath = filePath,
                        quickFix = QuickFixSpec("Run '$daemon' in background (append ' &')", trimmedEnd, trimmedEnd, " &")
                    )
                }

                // QNX8-BF-004: Missing waitfor after slogger2 or io-sock
                if (trimmed.startsWith("slogger2") && !hasWaitforSlog2) {
                    val indent = rawLine.takeWhile { it == ' ' || it == '\t' }
                    diagnostics += QnxDiagnostic(
                        ruleId = "QNX8-BF-004",
                        severity = QnxSeverity.WARNING,
                        message = "Missing 'waitfor /dev/slog2 5' after starting slogger2; dependent services may race during boot.",
                        line = lineNum,
                        startOffset = lineStart + rawLine.indexOf("slogger2"),
                        endOffset = lineEnd,
                        filePath = filePath,
                        quickFix = QuickFixSpec("Insert 'waitfor /dev/slog2 5'", lineEnd, lineEnd, "\n${indent}waitfor /dev/slog2 5")
                    )
                }

                if (trimmed.startsWith("io-sock") && !hasWaitforSocket) {
                    val indent = rawLine.takeWhile { it == ' ' || it == '\t' }
                    diagnostics += QnxDiagnostic(
                        ruleId = "QNX8-BF-004",
                        severity = QnxSeverity.WARNING,
                        message = "Missing 'waitfor /dev/socket 5' after starting io-sock; network clients may fail on boot.",
                        line = lineNum,
                        startOffset = lineStart + rawLine.indexOf("io-sock"),
                        endOffset = lineEnd,
                        filePath = filePath,
                        quickFix = QuickFixSpec("Insert 'waitfor /dev/socket 5'", lineEnd, lineEnd, "\n${indent}waitfor /dev/socket 5")
                    )
                }
            }

            // QNX8-BF-005: World-writable IFS entry
            for (match in WORLD_WRITABLE_REGEX.findAll(codeOnly)) {
                val s = lineStart + match.range.first
                val e = lineStart + match.range.last + 1
                diagnostics += QnxDiagnostic(
                    ruleId = "QNX8-BF-005",
                    severity = QnxSeverity.WARNING,
                    message = "World-writable IFS permissions (${match.value}) violate QNX least-privilege hardening.",
                    line = lineNum,
                    startOffset = s,
                    endOffset = e,
                    filePath = filePath,
                    quickFix = QuickFixSpec("Harden permissions to 'perms=0755'", s, e, "perms=0755")
                )
            }

            // QNX8-BF-006: Root uid=0 without secpolpush
            if (!hasSecpolPush) {
                for (match in ROOT_UID_REGEX.findAll(codeOnly)) {
                    val s = lineStart + match.range.first
                    val e = lineStart + match.range.last + 1
                    diagnostics += QnxDiagnostic(
                        ruleId = "QNX8-BF-006",
                        severity = QnxSeverity.WARNING,
                        message = "Root privileges (${match.value}) declared without 'secpolpush' in buildfile. Consider confining services with QNX 8.0 secpol.",
                        line = lineNum,
                        startOffset = s,
                        endOffset = e,
                        filePath = filePath
                    )
                }
            }

            // QNX8-BF-007: Legacy QNX 7.x APS scheduler references
            for (match in APS_REGEX.findAll(codeOnly)) {
                val s = lineStart + match.range.first
                val e = lineStart + match.range.last + 1
                diagnostics += QnxDiagnostic(
                    ruleId = "QNX8-BF-007",
                    severity = QnxSeverity.ERROR,
                    message = "QNX 7.x Adaptive Partitioning ('${match.value}') is removed in QNX 8.0. Use QNX 8.0 constant-time scheduling or SCHED_SPORADIC.",
                    line = lineNum,
                    startOffset = s,
                    endOffset = e,
                    filePath = filePath
                )
            }

            offset = lineEnd + 1
        }

        return diagnostics
    }
}
