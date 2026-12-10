package io.github.qnxtoolkit.analysis

object QnxSecpolAnalyzer {
    private val TYPE_DECL_REGEX = Regex("""^\s*type\s+([a-zA-Z_][a-zA-Z0-9_]*)\s*;""")
    private val ALLOW_ALL_REGEX = Regex("""\ballow_all\b""")
    private val DANGEROUS_ABILITIES = setOf(
        "PROCMGR_AID_ROOT",
        "PROCMGR_AID_MEM_PHYS",
        "PROCMGR_AID_PROCMGR_SETUID",
        "PROCMGR_AID_ABILITY"
    )
    private val RULE_TYPE_REF_REGEX = Regex("""^\s*(?:allow|allow_attach|allow_link|allow_channel)\s+([a-zA-Z_][a-zA-Z0-9_]*)(?:\s+([a-zA-Z_][a-zA-Z0-9_]*))?""")
    private val BUILTIN_TYPES = setOf("self", "default", "procnto_t")

    fun analyze(text: String, filePath: String = ""): List<QnxDiagnostic> {
        val diagnostics = mutableListOf<QnxDiagnostic>()
        val lines = text.split("\n")
        val declaredTypes = mutableMapOf<String, Int>()

        // Pass 1: collect type declarations & detect duplicates
        var offset = 0
        for ((idx, rawLine) in lines.withIndex()) {
            val lineNum = idx + 1
            val lineStart = offset
            val codeOnly = rawLine.substringBefore('#')
            val m = TYPE_DECL_REGEX.find(codeOnly)
            if (m != null) {
                val typeName = m.groupValues[1]
                val s = lineStart + m.groups[1]!!.range.first
                val e = lineStart + m.groups[1]!!.range.last + 1
                if (typeName in declaredTypes) {
                    diagnostics += QnxDiagnostic(
                        ruleId = "QNX8-SP-001",
                        severity = QnxSeverity.WARNING,
                        message = "Duplicate secpol type declaration '$typeName' (first declared on line ${declaredTypes[typeName]}).",
                        line = lineNum,
                        startOffset = s,
                        endOffset = e,
                        filePath = filePath
                    )
                } else {
                    declaredTypes[typeName] = lineNum
                }
            }
            offset += rawLine.length + 1
        }

        // Pass 2: audit rules, abilities, and undefined types
        offset = 0
        for ((idx, rawLine) in lines.withIndex()) {
            val lineNum = idx + 1
            val lineStart = offset
            val codeOnly = rawLine.substringBefore('#')

            for (m in ALLOW_ALL_REGEX.findAll(codeOnly)) {
                val s = lineStart + m.range.first
                val e = lineStart + m.range.last + 1
                diagnostics += QnxDiagnostic(
                    ruleId = "QNX8-SP-002",
                    severity = QnxSeverity.ERROR,
                    message = "'allow_all' defeats QNX 8.0 least-privilege isolation. Replace with explicit 'allow' rules.",
                    line = lineNum,
                    startOffset = s,
                    endOffset = e,
                    filePath = filePath
                )
            }

            for (ability in DANGEROUS_ABILITIES) {
                val idxAb = codeOnly.indexOf(ability)
                if (idxAb >= 0) {
                    diagnostics += QnxDiagnostic(
                        ruleId = "QNX8-SP-003",
                        severity = QnxSeverity.WARNING,
                        message = "High-privilege ability '$ability' granted. Verify whether a narrower ability or range restriction is sufficient.",
                        line = lineNum,
                        startOffset = lineStart + idxAb,
                        endOffset = lineStart + idxAb + ability.length,
                        filePath = filePath
                    )
                }
            }

            val refMatch = RULE_TYPE_REF_REGEX.find(codeOnly)
            if (refMatch != null) {
                val subject = refMatch.groupValues[1]
                if (subject !in declaredTypes && subject !in BUILTIN_TYPES) {
                    val g = refMatch.groups[1]!!
                    val s = lineStart + g.range.first
                    val e = lineStart + g.range.last + 1
                    diagnostics += QnxDiagnostic(
                        ruleId = "QNX8-SP-004",
                        severity = QnxSeverity.ERROR,
                        message = "Undefined secpol type '$subject'. Declare 'type $subject;' before referencing it.",
                        line = lineNum,
                        startOffset = s,
                        endOffset = e,
                        filePath = filePath,
                        quickFix = QuickFixSpec("Declare 'type $subject;' at top of file", 0, 0, "type $subject;\n")
                    )
                }
            }

            offset += rawLine.length + 1
        }

        return diagnostics
    }
}
