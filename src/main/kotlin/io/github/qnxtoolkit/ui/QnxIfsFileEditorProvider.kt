package io.github.qnxtoolkit.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileEditor.*
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import com.intellij.ui.JBSplitter
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import io.github.qnxtoolkit.ifs.IfsEntry
import io.github.qnxtoolkit.ifs.IfsImageReport
import io.github.qnxtoolkit.ifs.QnxIfsParser
import java.awt.*
import java.beans.PropertyChangeListener
import java.io.File
import javax.swing.*
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.table.AbstractTableModel

/**
 * Full-screen native JetBrains Custom File Editor for QNX .ifs bootable binary images.
 * - Virtualized AbstractTableModel ready for 20MB+ / 500-node real mkifs images
 * - Wrapped Decompiled Boot Script (.script) so long paths are never clipped
 * - Real payload extraction & file-to-file binary diff
 */
class QnxIfsFileEditorProvider : FileEditorProvider, DumbAware {
    override fun accept(project: Project, file: VirtualFile): Boolean {
        return file.extension?.lowercase() == "ifs"
    }

    override fun createEditor(project: Project, file: VirtualFile): FileEditor {
        return QnxIfsStudioEditor(project, file)
    }

    override fun getEditorTypeId(): String = "qnx-ifs-studio-editor"
    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR
}

private class IfsEntriesTableModel(private var entries: List<IfsEntry>) : AbstractTableModel() {
    private val cols = arrayOf("Path", "Type", "Mode", "Size", "Offset")
    fun setEntries(newEntries: List<IfsEntry>) {
        entries = newEntries
        fireTableDataChanged()
    }
    fun getEntryAt(row: Int): IfsEntry? = entries.getOrNull(row)
    override fun getRowCount(): Int = entries.size
    override fun getColumnCount(): Int = cols.size
    override fun getColumnName(column: Int): String = cols[column]
    override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
        val e = entries[rowIndex]
        return when (columnIndex) {
            0 -> e.path
            1 -> e.type
            2 -> e.modeOctal
            3 -> formatBytes(e.size.toLong())
            else -> "0x${e.offset.toString(16)}"
        }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format("%.2f MB", bytes / (1024.0 * 1024.0))
    bytes >= 10 * 1024 -> String.format("%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

private class QnxIfsStudioEditor(
    private val project: Project,
    private val file: VirtualFile
) : UserDataHolderBase(), FileEditor {

    private val root = JPanel(BorderLayout())

    init {
        val rawBytes = runCatching { file.contentsToByteArray() }.getOrDefault(ByteArray(0))
        val report: IfsImageReport? = runCatching { QnxIfsParser.parse(rawBytes, file.name) }.getOrNull()

        if (report == null) {
            root.add(JLabel("Unable to parse '${file.name}' as a valid QNX ImageFS (.ifs) binary.", SwingConstants.CENTER), BorderLayout.CENTER)
        } else {
            val cards = JPanel(GridLayout(1, 5, 8, 0)).apply {
                border = BorderFactory.createCompoundBorder(
                    JBUI.Borders.customLineBottom(JBColor.border()),
                    JBUI.Borders.empty(10, 14)
                )
            }
            fun metricCard(label: String, value: String, tooltip: String? = null, color: Color? = null): JPanel = JPanel(BorderLayout()).apply {
                border = BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(JBColor.border(), 1, true),
                    JBUI.Borders.empty(6, 10)
                )
                if (tooltip != null) toolTipText = tooltip
                add(JLabel(label).apply { foreground = JBColor.GRAY; font = font.deriveFont(11f) }, BorderLayout.NORTH)
                add(JLabel(value).apply {
                    font = Font(Font.MONOSPACED, Font.BOLD, 13)
                    if (color != null) foreground = color
                }, BorderLayout.CENTER)
            }

            val chkColor = if (report.checksumValid) JBColor(Color(46, 125, 50), Color(102, 204, 138)) else JBColor(Color(198, 40, 40), Color(244, 135, 113))
            val archShort = report.startupHeader?.machineShortName ?: "ImageFS"
            val archFull = report.startupHeader?.machineName ?: "Bare ImageFS"
            cards.add(metricCard("Architecture", archShort, archFull))
            cards.add(metricCard("32-bit Checksum", if (report.checksumValid) "VALID" else "MISMATCH", null, chkColor))
            cards.add(metricCard("Image Size", formatBytes(report.totalBytes.toLong()), "${report.totalBytes} bytes exact"))
            cards.add(metricCard("Entries", "${report.entries.size} nodes"))
            val bootKernelName = report.entries.firstOrNull { it.ino == report.bootIno }
                ?.path?.substringAfterLast('/')
                ?: "ino #${report.bootIno and 0x0FFFFFFF}"
            cards.add(metricCard("Boot Kernel", bootKernelName, "boot_ino = 0x${Integer.toHexString(report.bootIno)}"))

            val searchField = SearchTextField(false).apply {
                textEditor.emptyText.text = "Filter path..."
                preferredSize = Dimension(160, 26)
            }
            val extractBtn = JButton("Extract File", AllIcons.Actions.MenuSaveall).apply { isEnabled = false }
            val diffBtn = JButton("Compare with .ifs...", AllIcons.Actions.Diff)
            val showScriptBtn = JButton("Boot Script", AllIcons.FileTypes.Text)
            val leftTop = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
                border = JBUI.Borders.customLineBottom(JBColor.border())
                add(searchField)
                add(extractBtn)
                add(diffBtn)
                add(showScriptBtn)
            }

            val model = IfsEntriesTableModel(report.entries)
            val table = JBTable(model).apply {
                rowHeight = 25
                setShowGrid(false)
                autoResizeMode = JTable.AUTO_RESIZE_SUBSEQUENT_COLUMNS
                selectionModel.selectionMode = ListSelectionModel.SINGLE_SELECTION
                columnModel.getColumn(0).apply { preferredWidth = 240; minWidth = 170 }
                columnModel.getColumn(1).apply { preferredWidth = 48; maxWidth = 56 }
                columnModel.getColumn(2).apply { preferredWidth = 52; maxWidth = 60 }
                columnModel.getColumn(3).apply { preferredWidth = 76; maxWidth = 96 }
                columnModel.getColumn(4).apply { preferredWidth = 72; maxWidth = 90 }
            }

            searchField.addDocumentListener(object : DocumentListener {
                fun refilter() {
                    val q = searchField.text.trim().lowercase()
                    model.setEntries(
                        report.entries.filter { q.isEmpty() || it.path.lowercase().contains(q) || it.type.lowercase().contains(q) }
                    )
                }
                override fun insertUpdate(e: DocumentEvent?) = refilter()
                override fun removeUpdate(e: DocumentEvent?) = refilter()
                override fun changedUpdate(e: DocumentEvent?) = refilter()
            })

            val rightTitle = JLabel("Decompiled Boot Script (.script)").apply {
                font = font.deriveFont(Font.BOLD, 12f)
                border = BorderFactory.createCompoundBorder(
                    JBUI.Borders.customLineBottom(JBColor.border()),
                    JBUI.Borders.empty(8, 12)
                )
            }
            val rightArea = JTextArea().apply {
                isEditable = false
                lineWrap = true
                wrapStyleWord = true
                font = Font(Font.MONOSPACED, Font.PLAIN, 12)
                border = JBUI.Borders.empty(10, 12)
                text = report.bootScriptLines.joinToString("\n").ifEmpty { "# No tokenized boot script found." }
            }

            table.selectionModel.addListSelectionListener {
                val entry = model.getEntryAt(table.selectedRow)
                extractBtn.isEnabled = entry != null && QnxIfsParser.extractEntryBytes(rawBytes, report, entry) != null
            }

            extractBtn.addActionListener {
                val entry = model.getEntryAt(table.selectedRow) ?: return@addActionListener
                val payload = QnxIfsParser.extractEntryBytes(rawBytes, report, entry) ?: return@addActionListener
                val basePath = project.basePath ?: return@addActionListener
                val outDir = File(basePath, "extracted-ifs").apply { mkdirs() }
                val outFile = File(outDir, File(entry.path).name)
                outFile.writeBytes(payload)
                LocalFileSystem.getInstance().refreshAndFindFileByIoFile(outFile)?.let { vf ->
                    OpenFileDescriptor(project, vf, 0, 0).navigate(true)
                }
            }

            fun runDiffWith(otherVf: VirtualFile) {
                val otherReport = runCatching {
                    QnxIfsParser.parse(otherVf.contentsToByteArray(), otherVf.name)
                }.getOrNull()
                if (otherReport == null) {
                    rightTitle.text = "IFS Diff Error"
                    rightArea.text = "Selected file '${otherVf.name}' is not a valid QNX .ifs image."
                    return
                }
                val diffs = QnxIfsParser.diff(report, otherReport)
                rightTitle.text = "IFS Binary Diff: ${file.name} -> ${otherVf.name} (${diffs.size} change(s))"
                rightArea.text = if (diffs.isEmpty()) {
                    "No structural differences between ${file.name} and ${otherVf.name}."
                } else {
                    diffs.joinToString("\n") { d -> "[${d.status.name}] ${d.path}  --  ${d.detail}" }
                }
            }

            diffBtn.addActionListener {
                val siblings = file.parent?.children
                    ?.filter { !it.isDirectory && it.extension?.lowercase() == "ifs" && it.path != file.path }
                    ?.sortedBy { it.name }
                    .orEmpty()
                if (siblings.isNotEmpty()) {
                    val menu = JPopupMenu()
                    for (sib in siblings) {
                        menu.add(JMenuItem(sib.name, AllIcons.FileTypes.Archive).apply {
                            addActionListener { runDiffWith(sib) }
                        })
                    }
                    menu.addSeparator()
                    menu.add(JMenuItem("Browse other .ifs...", AllIcons.Actions.MenuOpen).apply {
                        addActionListener {
                            val desc = FileChooserDescriptorFactory.createSingleFileDescriptor("ifs")
                            desc.title = "Select Target .ifs Image to Compare Against ${file.name}"
                            FileChooser.chooseFile(desc, project, file.parent)?.let { runDiffWith(it) }
                        }
                    })
                    menu.show(diffBtn, 0, diffBtn.height)
                } else {
                    val desc = FileChooserDescriptorFactory.createSingleFileDescriptor("ifs")
                    desc.title = "Select Target .ifs Image to Compare Against ${file.name}"
                    FileChooser.chooseFile(desc, project, file.parent)?.let { runDiffWith(it) }
                }
            }

            showScriptBtn.addActionListener {
                rightTitle.text = "Decompiled Boot Script (.script)"
                rightArea.text = report.bootScriptLines.joinToString("\n").ifEmpty { "# No tokenized boot script found." }
            }

            val leftPane = JPanel(BorderLayout()).apply {
                add(leftTop, BorderLayout.NORTH)
                add(JBScrollPane(table).apply { border = JBUI.Borders.empty() }, BorderLayout.CENTER)
            }
            val rightPane = JPanel(BorderLayout()).apply {
                add(rightTitle, BorderLayout.NORTH)
                add(JBScrollPane(rightArea).apply { border = JBUI.Borders.empty() }, BorderLayout.CENTER)
            }

            val splitter = JBSplitter(false, 0.54f).apply {
                firstComponent = leftPane
                secondComponent = rightPane
            }

            root.add(cards, BorderLayout.NORTH)
            root.add(splitter, BorderLayout.CENTER)
        }
    }

    override fun getComponent(): JComponent = root
    override fun getPreferredFocusedComponent(): JComponent = root
    override fun getName(): String = "IFS Studio"
    override fun setState(state: FileEditorState) {}
    override fun isModified(): Boolean = false
    override fun isValid(): Boolean = file.isValid
    override fun addPropertyChangeListener(listener: PropertyChangeListener) {}
    override fun removePropertyChangeListener(listener: PropertyChangeListener) {}
    override fun getFile(): VirtualFile = file
    override fun dispose() {}
}
