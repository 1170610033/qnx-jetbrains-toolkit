package io.github.qnxtoolkit.analysis

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile

class QnxReplaceQuickFix(private val spec: QuickFixSpec) : IntentionAction {
    override fun getText(): String = spec.title
    override fun getFamilyName(): String = "QNX 8.0 Quick-Fix"
    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?): Boolean = file != null && editor != null
    override fun startInWriteAction(): Boolean = false

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        val doc = editor?.document ?: return
        WriteCommandAction.runWriteCommandAction(project) {
            val safeStart = spec.replaceStart.coerceIn(0, doc.textLength)
            val safeEnd = spec.replaceEnd.coerceIn(safeStart, doc.textLength)
            doc.replaceString(safeStart, safeEnd, spec.replacement)
        }
    }
}

private fun emitDiagnostics(diagnostics: List<QnxDiagnostic>, fileLength: Int, holder: AnnotationHolder) {
    for (d in diagnostics) {
        val severity = when (d.severity) {
            QnxSeverity.ERROR -> HighlightSeverity.ERROR
            QnxSeverity.WARNING -> HighlightSeverity.WARNING
            QnxSeverity.INFO -> HighlightSeverity.WEAK_WARNING
        }
        val start = d.startOffset.coerceIn(0, fileLength)
        val end = d.endOffset.coerceIn(start, fileLength)
        val range = if (end > start) TextRange(start, end) else TextRange(start, (start + 1).coerceAtMost(fileLength))
        val builder = holder.newAnnotation(severity, "[${d.ruleId}] ${d.message}").range(range)
        if (d.quickFix != null) {
            builder.withFix(QnxReplaceQuickFix(d.quickFix))
        }
        builder.create()
    }
}

class QnxBuildAnnotator : Annotator, com.intellij.openapi.project.DumbAware {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        if (element !is PsiFile) return
        val text = element.text
        val diagnostics = QnxBuildAnalyzer.analyze(text, element.name)
        emitDiagnostics(diagnostics, text.length, holder)
    }
}

class QnxSecpolAnnotator : Annotator, com.intellij.openapi.project.DumbAware {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        if (element !is PsiFile) return
        val text = element.text
        val diagnostics = QnxSecpolAnalyzer.analyze(text, element.name)
        emitDiagnostics(diagnostics, text.length, holder)
    }
}

/**
 * Universal C/C++ QNX 8.0 inline annotator that works in BOTH CLion and IntelliJ IDEA
 * (even when the commercial C/C++ plugin is not installed) by filtering on file extension.
 */
class QnxUniversalCCppAnnotator : Annotator, com.intellij.openapi.project.DumbAware {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        if (element !is PsiFile) return
        val ext = element.virtualFile?.extension?.lowercase() ?: return
        if (ext !in setOf("c", "cpp", "cc", "h", "hpp")) return
        val text = element.text
        val diagnostics = QnxCCppAnalyzer.analyze(text, element.name)
        emitDiagnostics(diagnostics, text.length, holder)
    }
}
