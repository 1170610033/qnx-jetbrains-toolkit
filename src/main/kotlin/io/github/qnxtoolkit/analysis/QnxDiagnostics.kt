package io.github.qnxtoolkit.analysis

enum class QnxSeverity {
    ERROR,
    WARNING,
    INFO
}

data class QuickFixSpec(
    val title: String,
    val replaceStart: Int,
    val replaceEnd: Int,
    val replacement: String
)

data class QnxDiagnostic(
    val ruleId: String,
    val severity: QnxSeverity,
    val message: String,
    val line: Int, // 1-based
    val startOffset: Int,
    val endOffset: Int,
    val filePath: String = "",
    val quickFix: QuickFixSpec? = null
)
