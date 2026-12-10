package io.github.qnxtoolkit.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.*
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import io.github.qnxtoolkit.analysis.QnxBuildAnalyzer
import io.github.qnxtoolkit.analysis.QnxDiagnostic
import io.github.qnxtoolkit.analysis.QnxSeverity
import java.awt.*
import java.beans.PropertyChangeListener
import javax.swing.*

/**
 * Native JetBrains Split Editor (Code | Live Preview) for QNX .build / .bld files.
 * Right pane updates on every keystroke with QNX 8.0 Readiness Score, visual boot pipeline,
 * and 1-click "Migrate to QNX 8.0" auto-fix.
 */
class QnxBuildSplitEditorProvider : FileEditorProvider, DumbAware {
    override fun accept(project: Project, file: VirtualFile): Boolean {
        val ext = file.extension?.lowercase() ?: return false
        return ext in setOf("build", "bld")
    }

    override fun createEditor(project: Project, file: VirtualFile): FileEditor {
        val textEditor = TextEditorProvider.getInstance().createEditor(project, file) as TextEditor
        val preview = QnxBuildPreviewEditor(project, file, textEditor)
        return TextEditorWithPreview(
            textEditor,
            preview,
            "QNX 8.0 Buildfile",
            TextEditorWithPreview.Layout.SHOW_EDITOR_AND_PREVIEW
        )
    }

    override fun getEditorTypeId(): String = "qnx-build-split-editor"
    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR
}

private class QnxBuildPreviewEditor(
    private val project: Project,
    private val file: VirtualFile,
    private val textEditor: TextEditor
) : UserDataHolderBase(), FileEditor {

    private val root = JPanel(BorderLayout())
    private val scoreLabel = JLabel("—").apply { font = Font(Font.MONOSPACED, Font.BOLD, 24) }
    private val statusBadge = JLabel("").apply { font = font.deriveFont(Font.BOLD, 12f) }
    private val migrateBtn = JButton("Migrate to QNX 8.0", AllIcons.Actions.IntentionBulb)
    private val pipelineContainer = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = JBUI.Borders.empty(12, 16)
    }

    private var currentDiagnostics: List<QnxDiagnostic> = emptyList()
    private val document: Document? = FileDocumentManager.getInstance().getDocument(file)
    private val docListener = object : DocumentListener {
        override fun documentChanged(event: DocumentEvent) {
            SwingUtilities.invokeLater { refresh() }
        }
    }

    init {
        val header = JPanel(BorderLayout(12, 0)).apply {
            border = BorderFactory.createCompoundBorder(
                JBUI.Borders.customLineBottom(JBColor.border()),
                JBUI.Borders.empty(12, 16)
            )
            val left = JPanel(FlowLayout(FlowLayout.LEFT, 10, 0)).apply {
                isOpaque = false
                add(scoreLabel)
                add(statusBadge)
            }
            add(left, BorderLayout.WEST)
            add(migrateBtn, BorderLayout.EAST)
        }

        migrateBtn.addActionListener { applyAllFixesInDocument() }

        root.add(header, BorderLayout.NORTH)
        root.add(JBScrollPane(pipelineContainer).apply {
            border = JBUI.Borders.empty()
            verticalScrollBar.unitIncrement = 16
        }, BorderLayout.CENTER)

        document?.addDocumentListener(docListener, this)
        refresh()
    }

    private fun applyAllFixesInDocument() {
        val doc = document ?: return
        val fixes = currentDiagnostics.mapNotNull { it.quickFix }.sortedByDescending { it.replaceStart }
        if (fixes.isEmpty()) return
        WriteCommandAction.runWriteCommandAction(project) {
            var lastStart = Int.MAX_VALUE
            for (fix in fixes) {
                if (fix.replaceEnd > lastStart) continue
                val s = fix.replaceStart.coerceIn(0, doc.textLength)
                val e = fix.replaceEnd.coerceIn(s, doc.textLength)
                doc.replaceString(s, e, fix.replacement)
                lastStart = s
            }
        }
        FileDocumentManager.getInstance().saveDocument(doc)
        refresh()
    }

    private fun jumpToLine(line: Int) {
        OpenFileDescriptor(project, file, (line - 1).coerceAtLeast(0), 0).navigate(true)
    }

    private fun refresh() {
        val text = document?.text ?: runCatching { String(file.contentsToByteArray(), Charsets.UTF_8) }.getOrDefault("")
        val diags = QnxBuildAnalyzer.analyze(text, file.path)
        currentDiagnostics = diags

        val errors = diags.count { it.severity == QnxSeverity.ERROR }
        val warns = diags.count { it.severity == QnxSeverity.WARNING }
        val score = (100 - errors * 18 - warns * 7).coerceIn(0, 100)
        val fixable = diags.count { it.quickFix != null }

        scoreLabel.text = "$score/100"
        scoreLabel.foreground = when {
            errors > 0 -> JBColor(Color(198, 40, 40), Color(244, 135, 113))
            warns > 0 -> JBColor(Color(180, 115, 0), Color(235, 185, 85))
            else -> JBColor(Color(46, 125, 50), Color(102, 204, 138))
        }
        statusBadge.text = when {
            errors > 0 -> "QNX 8.0 Blocked · $errors error(s), $warns warning(s)"
            warns > 0 -> "QNX 8.0 Hardening · $warns warning(s)"
            else -> "QNX 8.0 Ready · All checks passed"
        }
        statusBadge.foreground = JBColor.GRAY

        migrateBtn.isVisible = fixable > 0
        migrateBtn.text = "Migrate to QNX 8.0 ($fixable auto-fix)"

        pipelineContainer.removeAll()

        // Section 1: Boot Sequence Pipeline
        pipelineContainer.add(sectionTitle("Boot Sequence Pipeline"))
        pipelineContainer.add(Box.createVerticalStrut(8))

        val stages = parseBootStages(text, diags)
        if (stages.isEmpty()) {
            pipelineContainer.add(JLabel("Add a .bootstrap or [+script] section to visualize boot stages.").apply {
                foreground = JBColor.GRAY
                alignmentX = Component.LEFT_ALIGNMENT
            })
        } else {
            for ((idx, st) in stages.withIndex()) {
                pipelineContainer.add(createStageCard(st))
                if (idx < stages.lastIndex) {
                    val arrow = JLabel("  ↓").apply {
                        foreground = JBColor.GRAY
                        font = Font(Font.MONOSPACED, Font.BOLD, 13)
                        alignmentX = Component.LEFT_ALIGNMENT
                    }
                    pipelineContainer.add(arrow)
                }
            }
        }

        // Section 2: Diagnostics in this Buildfile
        if (diags.isNotEmpty()) {
            pipelineContainer.add(Box.createVerticalStrut(18))
            pipelineContainer.add(sectionTitle("Migration & Security Findings (${diags.size})"))
            pipelineContainer.add(Box.createVerticalStrut(8))
            for (d in diags) {
                pipelineContainer.add(createDiagnosticCard(d))
                pipelineContainer.add(Box.createVerticalStrut(6))
            }
        }

        pipelineContainer.add(Box.createVerticalGlue())
        pipelineContainer.revalidate()
        pipelineContainer.repaint()
    }

    private data class BootStage(val phase: String, val command: String, val line: Int, val issue: QnxDiagnostic?)

    private fun parseBootStages(text: String, diags: List<QnxDiagnostic>): List<BootStage> {
        val diagByLine = diags.associateBy { it.line }
        val stages = mutableListOf<BootStage>()
        var section = ""
        text.lines().forEachIndexed { idx, raw ->
            val lineNo = idx + 1
            val trimmed = raw.substringBefore('#').trim()
            if (trimmed.isEmpty()) return@forEachIndexed
            when {
                trimmed.contains(".bootstrap") -> section = "BOOTSTRAP"
                trimmed.contains(".script") -> section = "SCRIPT"
                trimmed == "}" -> section = ""
                section == "BOOTSTRAP" || section == "SCRIPT" -> {
                    stages += BootStage(section, trimmed, lineNo, diagByLine[lineNo])
                }
            }
        }
        return stages
    }

    private fun sectionTitle(title: String): JLabel = JLabel(title).apply {
        font = font.deriveFont(Font.BOLD, 13f)
        alignmentX = Component.LEFT_ALIGNMENT
    }

    private fun createStageCard(st: BootStage): JPanel {
        val accent = when (st.issue?.severity) {
            QnxSeverity.ERROR -> JBColor(Color(198, 40, 40), Color(224, 92, 92))
            QnxSeverity.WARNING -> JBColor(Color(180, 115, 0), Color(230, 168, 40))
            else -> if (st.phase == "BOOTSTRAP") JBColor(Color(52, 115, 210), Color(88, 157, 246)) else JBColor(Color(46, 125, 50), Color(78, 180, 110))
        }
        return JPanel(BorderLayout(8, 2)).apply {
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 52)
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 3, 0, 0, accent),
                BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(JBColor.border(), 1),
                    JBUI.Borders.empty(6, 10)
                )
            )
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            val cmdLabel = JLabel(st.command).apply { font = Font(Font.MONOSPACED, Font.PLAIN, 12) }
            val meta = JLabel("${st.phase} · line ${st.line}").apply {
                foreground = JBColor.GRAY
                font = font.deriveFont(11f)
            }
            add(cmdLabel, BorderLayout.CENTER)
            add(meta, BorderLayout.EAST)
            if (st.issue != null) {
                add(JLabel(st.issue.message).apply {
                    foreground = accent
                    font = font.deriveFont(11f)
                }, BorderLayout.SOUTH)
            }
            addMouseListener(object : java.awt.event.MouseAdapter() {
                override fun mouseClicked(e: java.awt.event.MouseEvent) = jumpToLine(st.line)
            })
        }
    }

    private fun createDiagnosticCard(d: QnxDiagnostic): JPanel {
        val icon = if (d.severity == QnxSeverity.ERROR) AllIcons.General.Error else AllIcons.General.Warning
        return JPanel(BorderLayout(8, 4)).apply {
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 68)
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(JBColor.border(), 1, true),
                JBUI.Borders.empty(6, 10)
            )
            val top = JLabel("${d.ruleId}  (line ${d.line})", icon, SwingConstants.LEFT).apply {
                font = Font(Font.MONOSPACED, Font.BOLD, 11)
            }
            val msg = JLabel("<html>${d.message}</html>").apply { font = font.deriveFont(12f) }
            val textCol = JPanel(BorderLayout(0, 3)).apply {
                isOpaque = false
                add(top, BorderLayout.NORTH)
                add(msg, BorderLayout.CENTER)
            }
            add(textCol, BorderLayout.CENTER)
            val btn = JButton(if (d.quickFix != null) "Fix" else "Go", if (d.quickFix != null) AllIcons.Actions.IntentionBulb else AllIcons.Actions.EditSource)
            btn.addActionListener {
                if (d.quickFix != null && document != null) {
                    WriteCommandAction.runWriteCommandAction(project) {
                        val s = d.quickFix.replaceStart.coerceIn(0, document.textLength)
                        val e = d.quickFix.replaceEnd.coerceIn(s, document.textLength)
                        document.replaceString(s, e, d.quickFix.replacement)
                    }
                    FileDocumentManager.getInstance().saveDocument(document)
                    refresh()
                } else {
                    jumpToLine(d.line)
                }
            }
            add(btn, BorderLayout.EAST)
        }
    }

    override fun getComponent(): JComponent = root
    override fun getPreferredFocusedComponent(): JComponent = textEditor.preferredFocusedComponent ?: root
    override fun getName(): String = "QNX 8.0 Preview"
    override fun setState(state: FileEditorState) {}
    override fun isModified(): Boolean = false
    override fun isValid(): Boolean = file.isValid
    override fun addPropertyChangeListener(listener: PropertyChangeListener) {}
    override fun removePropertyChangeListener(listener: PropertyChangeListener) {}
    override fun getFile(): VirtualFile = file
    override fun dispose() {}
}
