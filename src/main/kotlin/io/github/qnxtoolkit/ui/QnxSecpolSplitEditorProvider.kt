package io.github.qnxtoolkit.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileEditor.*
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import com.intellij.ui.JBSplitter
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import io.github.qnxtoolkit.analysis.CapabilityStatus
import io.github.qnxtoolkit.analysis.SecpolInferenceEngine
import java.awt.*
import java.beans.PropertyChangeListener
import java.io.File
import javax.swing.*

/**
 * Native JetBrains Split Editor (Code 56% | Live Capability Drift Graph 44%) for QNX .secpol files.
 * - Preserves QNX library-implicit rules (libslog2 -> /dev/slog2 & allow_link slogger2_t)
 * - Supports importing real QNX `secpolgenerate` runtime output to merge with static analysis
 * - Side-by-side Diff confirmation dialog before applying changes
 */
class QnxSecpolSplitEditorProvider : FileEditorProvider, DumbAware {
    override fun accept(project: Project, file: VirtualFile): Boolean {
        return file.extension?.lowercase() == "secpol"
    }

    override fun createEditor(project: Project, file: VirtualFile): FileEditor {
        val textEditor = TextEditorProvider.getInstance().createEditor(project, file) as TextEditor
        val preview = QnxSecpolPreviewEditor(project, file, textEditor)
        val split = TextEditorWithPreview(
            textEditor,
            preview,
            "QNX 8.0 Secpol",
            TextEditorWithPreview.Layout.SHOW_EDITOR_AND_PREVIEW
        )
        // Ensure left code pane gets 56% width so .secpol lines are never squeezed or clipped
        SwingUtilities.invokeLater {
            findFirstSplitter(split.component)?.proportion = 0.56f
        }
        return split
    }

    private fun findFirstSplitter(comp: Component): Splitter? {
        if (comp is Splitter) return comp
        if (comp is Container) {
            for (c in comp.components) {
                val found = findFirstSplitter(c)
                if (found != null) return found
            }
        }
        return null
    }

    override fun getEditorTypeId(): String = "qnx-secpol-split-editor"
    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR
}

private class QnxSecpolPreviewEditor(
    private val project: Project,
    private val file: VirtualFile,
    private val textEditor: TextEditor
) : UserDataHolderBase(), FileEditor {

    private val root = JPanel(BorderLayout())
    private val statusLabel = JLabel("Analyzing C/C++ syscalls vs .secpol...").apply {
        font = font.deriveFont(Font.BOLD, 12f)
    }
    private val importRuntimeBtn = JButton("Import secpolgenerate...", AllIcons.Actions.MenuOpen).apply {
        toolTipText = "Import real target `secpolgenerate` output to merge runtime-verified capabilities"
    }
    private val applyMinimalBtn = JButton("Review Diff...", AllIcons.Actions.Diff)
    private val graphPanel = SecpolGraphPanel { targetPath, line ->
        val vf = LocalFileSystem.getInstance().findFileByPath(targetPath) ?: return@SecpolGraphPanel
        OpenFileDescriptor(project, vf, (line - 1).coerceAtLeast(0), 0).navigate(true)
    }
    private val generatedArea = JTextArea().apply {
        isEditable = false
        font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        border = JBUI.Borders.empty(8, 12)
    }

    private var latestGeneratedSecpol: String = ""
    private var importedSecpolGenerateText: String? = null
    private val document: Document? = FileDocumentManager.getInstance().getDocument(file)
    private val docListener = object : DocumentListener {
        override fun documentChanged(event: DocumentEvent) {
            SwingUtilities.invokeLater { refresh() }
        }
    }

    init {
        val actions = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
            isOpaque = false
            add(importRuntimeBtn)
            add(applyMinimalBtn)
        }
        val header = JPanel(BorderLayout(8, 0)).apply {
            border = BorderFactory.createCompoundBorder(
                JBUI.Borders.customLineBottom(JBColor.border()),
                JBUI.Borders.empty(6, 10)
            )
            add(statusLabel, BorderLayout.CENTER)
            add(actions, BorderLayout.EAST)
        }

        importRuntimeBtn.addActionListener {
            val desc = FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor()
            desc.title = "Select QNX secpolgenerate Output File"
            val vf = FileChooser.chooseFile(desc, project, file.parent) ?: return@addActionListener
            importedSecpolGenerateText = runCatching { String(vf.contentsToByteArray(), Charsets.UTF_8) }.getOrNull()
            refresh()
        }

        applyMinimalBtn.addActionListener {
            val doc = document ?: return@addActionListener
            if (latestGeneratedSecpol.isBlank()) return@addActionListener
            val dlg = SecpolDiffConfirmDialog(project, file.name, doc.text, latestGeneratedSecpol)
            if (dlg.showAndGet()) {
                WriteCommandAction.runWriteCommandAction(project) {
                    doc.setText(latestGeneratedSecpol)
                }
                refresh()
            }
        }

        val bottomTitle = JLabel("Proposed Policy (Library-Implicit & allow_link preserved; click graph nodes to jump)").apply {
            foreground = JBColor.GRAY
            font = font.deriveFont(Font.BOLD, 11f)
            border = BorderFactory.createCompoundBorder(
                JBUI.Borders.customLineBottom(JBColor.border()),
                JBUI.Borders.empty(5, 12)
            )
        }
        val bottomPane = JPanel(BorderLayout()).apply {
            add(bottomTitle, BorderLayout.NORTH)
            add(JBScrollPane(generatedArea).apply { border = JBUI.Borders.empty() }, BorderLayout.CENTER)
        }

        val splitter = JBSplitter(true, 0.54f).apply {
            firstComponent = JBScrollPane(graphPanel).apply { border = JBUI.Borders.empty() }
            secondComponent = bottomPane
        }

        root.add(header, BorderLayout.NORTH)
        root.add(splitter, BorderLayout.CENTER)

        document?.addDocumentListener(docListener, this)
        refresh()
    }

    private fun refresh() {
        val basePath = project.basePath ?: return
        val liveText = document?.text
        val overrides = if (liveText != null) mapOf(File(file.path).absolutePath to liveText) else emptyMap()
        val rtLog = importedSecpolGenerateText

        ApplicationManager.getApplication().executeOnPooledThread {
            val res = SecpolInferenceEngine.auditWorkspace(File(basePath), overrides, rtLog)
            SwingUtilities.invokeLater {
                latestGeneratedSecpol = res.generatedSecpol
                graphPanel.updateAudit(res)
                generatedArea.text = res.generatedSecpol

                val verified = res.items.count { it.status == CapabilityStatus.VERIFIED }
                val libImp = res.items.count { it.status == CapabilityStatus.LIB_IMPLICIT }
                val missing = res.items.count { it.status == CapabilityStatus.MISSING }
                val review = res.items.count { it.status == CapabilityStatus.REVIEW }
                val rtTag = if (res.runtimeLogImported) " · +secpolgenerate" else ""

                statusLabel.text = "$verified OK · $libImp Lib-Implicit · $missing Missing · $review Review$rtTag"
                statusLabel.foreground = when {
                    missing > 0 -> JBColor(Color(198, 40, 40), Color(244, 135, 113))
                    review > 0 -> JBColor(Color(180, 115, 0), Color(235, 185, 85))
                    else -> JBColor(Color(46, 125, 50), Color(102, 204, 138))
                }
                applyMinimalBtn.isEnabled = missing > 0 || review > 0
            }
        }
    }

    override fun getComponent(): JComponent = root
    override fun getPreferredFocusedComponent(): JComponent = textEditor.preferredFocusedComponent ?: root
    override fun getName(): String = "Capability Graph"
    override fun setState(state: FileEditorState) {}
    override fun isModified(): Boolean = false
    override fun isValid(): Boolean = file.isValid
    override fun addPropertyChangeListener(listener: PropertyChangeListener) {}
    override fun removePropertyChangeListener(listener: PropertyChangeListener) {}
    override fun getFile(): VirtualFile = file
    override fun dispose() {}
}

/**
 * Side-by-side Diff confirmation dialog before modifying a .secpol file.
 */
private class SecpolDiffConfirmDialog(
    project: Project,
    fileName: String,
    private val currentText: String,
    private val proposedText: String
) : DialogWrapper(project) {
    init {
        title = "Review Least-Privilege Policy Diff — $fileName"
        setOKButtonText("Apply Policy")
        init()
    }

    override fun createCenterPanel(): JComponent {
        val leftArea = JTextArea(currentText, 16, 42).apply {
            isEditable = false
            font = Font(Font.MONOSPACED, Font.PLAIN, 12)
            border = JBUI.Borders.empty(6)
        }
        val rightArea = JTextArea(proposedText, 16, 42).apply {
            isEditable = false
            font = Font(Font.MONOSPACED, Font.PLAIN, 12)
            border = JBUI.Borders.empty(6)
        }
        val leftPane = JPanel(BorderLayout()).apply {
            add(JLabel("Current .secpol").apply { font = font.deriveFont(Font.BOLD); border = JBUI.Borders.empty(4) }, BorderLayout.NORTH)
            add(JBScrollPane(leftArea), BorderLayout.CENTER)
        }
        val rightPane = JPanel(BorderLayout()).apply {
            add(JLabel("Proposed .secpol (Library-Implicit & allow_link preserved)").apply {
                font = font.deriveFont(Font.BOLD)
                foreground = JBColor(Color(46, 125, 50), Color(102, 204, 138))
                border = JBUI.Borders.empty(4)
            }, BorderLayout.NORTH)
            add(JBScrollPane(rightArea), BorderLayout.CENTER)
        }
        return JBSplitter(false, 0.5f).apply {
            preferredSize = Dimension(820, 400)
            firstComponent = leftPane
            secondComponent = rightPane
        }
    }
}
