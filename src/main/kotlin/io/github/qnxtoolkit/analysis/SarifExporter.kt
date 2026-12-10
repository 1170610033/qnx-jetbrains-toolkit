package io.github.qnxtoolkit.analysis

import java.io.File

/**
 * Exports QNX 8.0 diagnostics into OASIS SARIF 2.1.0 JSON format
 * for GitHub Code Scanning and ISO 26262 safety compliance CI gates.
 */
object SarifExporter {
    fun toSarifJson(diagnostics: List<QnxDiagnostic>, basePath: String, toolVersion: String = "1.0.0"): String {
        val uniqueRules = diagnostics.map { it.ruleId }.distinct().sorted()
        val rulesJson = uniqueRules.joinToString(",\n") { id ->
            "            { \"id\": \"${escape(id)}\", \"shortDescription\": { \"text\": \"QNX 8.0 safety & migration rule $id\" } }"
        }

        val resultsJson = diagnostics.joinToString(",\n") { d ->
            val level = when (d.severity) {
                QnxSeverity.ERROR -> "error"
                QnxSeverity.WARNING -> "warning"
                QnxSeverity.INFO -> "note"
            }
            val relUri = d.filePath.removePrefix("$basePath/").replace('\\', '/')
            "            { \"ruleId\": \"${escape(d.ruleId)}\", \"level\": \"$level\", \"message\": { \"text\": \"${escape(d.message)}\" }, \"locations\": [{ \"physicalLocation\": { \"artifactLocation\": { \"uri\": \"${escape(relUri)}\" }, \"region\": { \"startLine\": ${d.line.coerceAtLeast(1)} } } }] }"
        }

        return "{\n" +
            "  \"\$schema\": \"https://json.schemastore.org/sarif-2.1.0.json\",\n" +
            "  \"version\": \"2.1.0\",\n" +
            "  \"runs\": [\n" +
            "    {\n" +
            "      \"tool\": {\n" +
            "        \"driver\": {\n" +
            "          \"name\": \"QNX 8.0 Toolkit for JetBrains\",\n" +
            "          \"version\": \"${escape(toolVersion)}\",\n" +
            "          \"rules\": [\n$rulesJson\n          ]\n" +
            "        }\n" +
            "      },\n" +
            "      \"results\": [\n$resultsJson\n      ]\n" +
            "    }\n" +
            "  ]\n" +
            "}\n"
    }

    fun writeToFile(diagnostics: List<QnxDiagnostic>, basePath: String, outFile: File) {
        outFile.writeText(toSarifJson(diagnostics, basePath))
    }

    private fun escape(s: String): String = s
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "")
        .replace("\t", "\\t")
}
