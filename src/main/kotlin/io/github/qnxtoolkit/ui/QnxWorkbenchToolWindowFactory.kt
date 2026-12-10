package io.github.qnxtoolkit.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.*
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.JBColor
import com.intellij.ui.JBSplitter
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import io.github.qnxtoolkit.analysis.*
import io.github.qnxtoolkit.ifs.QnxIfsParser
import io.github.qnxtoolkit.target.QnxBuildMode
import io.github.qnxtoolkit.target.QnxTargetConfigDialog
import io.github.qnxtoolkit.target.QnxTargetProfile
import io.github.qnxtoolkit.trace.QnxTraceEngine
import io.github.qnxtoolkit.trace.ThreadSpanState
import io.github.qnxtoolkit.trace.TraceSpan
import io.github.qnxtoolkit.trace.TraceSummary
import java.awt.*
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.io.File
import javax.swing.*
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.table.AbstractTableModel
import javax.swing.table.DefaultTableCellRenderer

/**
 * Ground-up JetBrains New UI native bottom Tool Window for QNX 8.0:
 *   0. Target & Build     — Single-row borderless ActionToolbar + Target Profile pill + 2-pane Console/Artifacts
 *   1. RT Trace Profiler  — Clean empty state + borderless toolbar + Demo Samples menu + Jump-to-C-Source
 *   2. Workspace Audit    — Native severity-icon table 1-to-1 reconciled with Status Bar + SARIF 2.1.0 export
 */
class QnxWorkbenchToolWindowFactory : ToolWindowFactory, DumbAware {
    companion object {
        fun openTab(project: Project, tabIndex: Int) {
            val tw = ToolWindowManager.getInstance(project).getToolWindow("QNX 8.0 Workbench") ?: return
            tw.show {
                val cm = tw.contentManager
                if (tabIndex in 0 until cm.contentCount) {
                    cm.getContent(tabIndex)?.let { cm.setSelectedContent(it, true) }
                }
            }
        }
    }

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val cf = ContentFactory.getInstance()
        val cm = toolWindow.contentManager
        val state = SharedWorkbenchState(project)
        cm.addContent(cf.createContent(buildTargetAndBuildPanel(project, state), "Target & Build", false))
        cm.addContent(cf.createContent(buildTraceProfilerPanel(project), "RT Trace Profiler", false))
        cm.addContent(cf.createContent(buildWorkspaceAuditPanel(project, state), "Workspace Audit", false))
    }

    private class SharedWorkbenchState(project: Project) {
        var profile: QnxTargetProfile = QnxTargetProfile.load(project.basePath)
        val onProfileChanged = mutableListOf<() -> Unit>()
        val onAuditUpdated = mutableListOf<(AuditSnapshot) -> Unit>()
    }

    private data class AuditSnapshot(
        val breakdown: WorkspaceAuditBreakdown,
        val buildFile: File?,
        val secpolFile: File?,
        val ifsFile: File?,
        val ifsSizeBytes: Long,
        val ifsValid: Boolean,
        val allDiagnostics: List<QnxDiagnostic>
    )

    private fun simpleAction(text: String, desc: String, icon: Icon, onRun: () -> Unit): AnAction =
        object : DumbAwareAction(text, desc, icon) {
            override fun actionPerformed(e: AnActionEvent) = onRun()
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
        }

    // -------------------------------------------------------------------------
    // Tab 0 (DEFAULT): Target & Build — Single-Row Native Toolbar + 2-Pane Split
    // -------------------------------------------------------------------------
    private fun buildTargetAndBuildPanel(project: Project, state: SharedWorkbenchState): JPanel {
        val root = JPanel(BorderLayout())

        // Compact borderless Target Profile Pill (replaces 5 cluttered inline inputs!)
        val profileDot = JBLabel("●").apply {
            foreground = JBColor(Color(46, 125, 50), Color(98, 198, 134))
            font = font.deriveFont(10f)
        }
        val profileText = JBLabel(state.profile.pillLabel()).apply {
            font = font.deriveFont(Font.BOLD, 12f)
        }
        val profileChevron = JBLabel("▾").apply {
            foreground = JBColor.GRAY
            font = font.deriveFont(11f)
        }
        val profilePill = JPanel(FlowLayout(FlowLayout.LEFT, 5, 2)).apply {
            isOpaque = true
            background = JBColor(Color(236, 239, 244), Color(46, 49, 56))
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(JBColor.border(), 1, true),
                JBUI.Borders.empty(1, 6)
            )
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            toolTipText = "Click to configure QNX 8.0 target profile (.qnx-target.json)"
            add(profileDot); add(profileText); add(profileChevron)
        }

        // Single high-contrast Primary CTA button
        val primaryBuildBtn = JButton("Build (qcc)", AllIcons.Actions.Compile).apply {
            putClientProperty("JButton.buttonType", "default")
            toolTipText = "Cross-compile workspace with QNX SDP 8.0 qcc"
        }

        // Console area with CardLayout (Native Empty State <-> Live Output Stream)
        val consoleCards = CardLayout()
        val consoleHost = JPanel(consoleCards)
        val console = JTextArea().apply {
            isEditable = false
            font = Font(Font.MONOSPACED, Font.PLAIN, 12)
            border = JBUI.Borders.empty(8, 12)
        }

        // Clickable compiler error navigation (file.c:42 -> jump straight to editor)
        val errorLineRegex = Regex("""([A-Za-z0-9_./-]+\.(?:c|cpp|cc|h|hpp|build|bld|secpol)):(\d+)""")
        console.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                val pos = console.viewToModel2D(e.point)
                val lineIdx = runCatching { console.getLineOfOffset(pos) }.getOrNull() ?: return
                val start = console.getLineStartOffset(lineIdx)
                val end = console.getLineEndOffset(lineIdx)
                val lineText = console.getText(start, end - start)
                val m = errorLineRegex.find(lineText) ?: return
                val fileName = File(m.groupValues[1]).name
                val lineNum = m.groupValues[2].toIntOrNull() ?: 1
                val basePath = project.basePath ?: return
                val found = File(basePath).walkTopDown()
                    .onEnter { it.name !in setOf(".git", "build", ".idea", "extracted-ifs") }
                    .firstOrNull { it.isFile && it.name == fileName } ?: return
                LocalFileSystem.getInstance().findFileByPath(found.absolutePath)?.let { vf ->
                    OpenFileDescriptor(project, vf, (lineNum - 1).coerceAtLeast(0), 0).navigate(true)
                }
            }
        })

        fun showConsole() {
            consoleCards.show(consoleHost, "CONSOLE")
        }

        fun resolveLocalWorkDir(): File {
            val base = File(project.basePath ?: ".")
            val sample = File(base, "samples/qnx8-rt-heartbeat")
            return if (sample.isDirectory) sample else base
        }

        fun runCommand(cmd: List<String>, workDir: File? = null) {
            showConsole()
            console.append("$ ${cmd.joinToString(" ")}\n")
            ApplicationManager.getApplication().executeOnPooledThread {
                try {
                    val pb = ProcessBuilder(cmd).redirectErrorStream(true)
                    if (workDir != null && workDir.isDirectory) pb.directory(workDir)
                    val proc = pb.start()
                    proc.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line -> SwingUtilities.invokeLater { console.append("$line\n") } }
                    }
                    val code = proc.waitFor()
                    SwingUtilities.invokeLater { console.append("[Exit code: $code]\n\n") }
                } catch (ex: Exception) {
                    SwingUtilities.invokeLater { console.append("[Error: ${ex.message}]\n\n") }
                }
            }
        }

        fun openProfileDialog() {
            val dlg = QnxTargetConfigDialog(project, state.profile)
            if (dlg.showAndGet()) {
                state.profile = dlg.resultProfile()
                if (dlg.shouldPersist()) {
                    QnxTargetProfile.save(project.basePath, state.profile)
                }
                state.onProfileChanged.forEach { it() }
            }
        }

        profilePill.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) = openProfileDialog()
        })

        fun sshBash(host: String, script: String, vararg extraArgs: String): List<String> {
            val escaped = script.replace("'", "'\\''")
            return listOf("ssh", *extraArgs, host, "bash -lc '$escaped'")
        }

        fun doBuildQcc() {
            val p = state.profile
            if (p.mode == QnxBuildMode.LOCAL_SDP) {
                runCommand(listOf("bash", "-lc", "([ -f ${p.sdpEnvScript} ] && source ${p.sdpEnvScript}); make qnx ARCH=${p.arch}"), resolveLocalWorkDir())
            } else {
                runCommand(sshBash(p.sshHost, "source ${p.sdpEnvScript} && cd ${p.remoteDir} && make qnx ARCH=${p.arch}"))
            }
        }

        fun doCheckSdp() {
            val p = state.profile
            if (p.mode == QnxBuildMode.LOCAL_SDP) {
                runCommand(listOf("bash", "-lc", "([ -f ${p.sdpEnvScript} ] && source ${p.sdpEnvScript}); echo \"QNX_HOST=\${QNX_HOST:-NOT_SET}\"; command -v qcc || echo 'qcc not found'; command -v mkifs || echo 'mkifs not found'"))
            } else {
                runCommand(sshBash(p.sshHost, "source ${p.sdpEnvScript} && qcc -V && which mkifs", "-o", "ConnectTimeout=5"))
            }
        }

        fun doSync() {
            val p = state.profile
            if (p.mode == QnxBuildMode.LOCAL_SDP) {
                showConsole()
                console.append("[Info] Local QNX SDP 8.0 mode active — no rsync required.\n\n")
                return
            }
            val localDir = resolveLocalWorkDir().absolutePath + "/"
            runCommand(listOf("rsync", "-avz", "--delete", localDir, "${p.sshHost}:${p.remoteDir}/"))
        }

        fun doBuildIfs() {
            val p = state.profile
            if (p.mode == QnxBuildMode.LOCAL_SDP) {
                runCommand(listOf("bash", "-lc", "([ -f ${p.sdpEnvScript} ] && source ${p.sdpEnvScript}); make ifs ARCH=${p.arch}"), resolveLocalWorkDir())
            } else {
                runCommand(sshBash(p.sshHost, "source ${p.sdpEnvScript} && cd ${p.remoteDir} && make ifs ARCH=${p.arch}"))
            }
        }

        fun doPullTelemetry() {
            val p = state.profile
            runCommand(sshBash(p.sshHost, "(cat /dev/qnxide 2>/dev/null || echo 'qnxide-agent not mounted') && pidin -F '%a|%N|%T|%p' | head -n 20 && slog2info | tail -n 15"))
        }

        primaryBuildBtn.addActionListener { doBuildQcc() }

        // Native JetBrains borderless ActionToolbar (zero boxed Swing buttons, accurate JetBrains icons!)
        val secondaryGroup = DefaultActionGroup().apply {
            add(simpleAction("Check SDP", "Verify QNX SDP 8.0 toolchain (qcc & mkifs)", AllIcons.Actions.Checked) { doCheckSdp() })
            add(simpleAction("Sync", "Sync workspace to remote QNX builder via rsync", AllIcons.Actions.Refresh) { doSync() })
            add(simpleAction("Build .ifs", "Build bootable QNX 8.0 ImageFS (.ifs) via mkifs", AllIcons.FileTypes.Archive) { doBuildIfs() })
            add(simpleAction("Pull Telemetry", "Fetch /dev/qnxide, pidin, and slog2info from target", AllIcons.Actions.Download) { doPullTelemetry() })
        }
        val secondaryToolbar = ActionManager.getInstance().createActionToolbar("QnxBuildPrimaryActions", secondaryGroup, true).apply {
            targetComponent = root
        }

        val rightGroup = DefaultActionGroup().apply {
            add(simpleAction("Clear Console", "Clear build output", AllIcons.Actions.GC) {
                console.text = ""
                consoleCards.show(consoleHost, "EMPTY")
            })
            add(simpleAction("Configure Target...", "Edit QNX 8.0 Target Profile (.qnx-target.json)", AllIcons.General.Settings) { openProfileDialog() })
        }
        val rightToolbar = ActionManager.getInstance().createActionToolbar("QnxBuildUtilityActions", rightGroup, true).apply {
            targetComponent = root
        }

        // Single sleek 34px top bar (replaces 3 stacked chrome rows!)
        val leftBar = JPanel(FlowLayout(FlowLayout.LEFT, 8, 3)).apply {
            isOpaque = false
            add(profilePill)
            add(primaryBuildBtn)
            add(secondaryToolbar.component)
        }
        val topBar = JPanel(BorderLayout()).apply {
            border = BorderFactory.createCompoundBorder(
                JBUI.Borders.customLineBottom(JBColor.border()),
                JBUI.Borders.empty(2, 8)
            )
            add(leftBar, BorderLayout.WEST)
            add(rightToolbar.component, BorderLayout.EAST)
        }

        // Native JetBrains Centered Empty State (replaces ugly 3-line README text in black box!)
        val emptySubtitle = JBLabel("Target: ${state.profile.pillLabel()} · Zero local SDP footprint").apply {
            foreground = JBColor.GRAY
            font = font.deriveFont(12f)
            alignmentX = Component.CENTER_ALIGNMENT
        }
        val emptyState = JPanel(GridBagLayout()).apply {
            val box = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                isOpaque = false
                add(JBLabel("Ready to build for QNX Neutrino 8.0").apply {
                    font = font.deriveFont(Font.BOLD, 13f)
                    foreground = JBColor.GRAY
                    alignmentX = Component.CENTER_ALIGNMENT
                })
                add(Box.createVerticalStrut(4))
                add(emptySubtitle)
                add(Box.createVerticalStrut(10))
                val links = JPanel(FlowLayout(FlowLayout.CENTER, 14, 0)).apply {
                    isOpaque = false
                    add(ActionLink("Run Build (qcc)") { doBuildQcc() })
                    add(ActionLink("Check SDP Toolchain") { doCheckSdp() })
                    add(ActionLink("Configure Target...") { openProfileDialog() })
                }
                add(links)
            }
            add(box)
        }

        consoleHost.add(emptyState, "EMPTY")
        consoleHost.add(JBScrollPane(console).apply { border = JBUI.Borders.empty() }, "CONSOLE")
        consoleCards.show(consoleHost, "EMPTY")

        // Right 32%: Compact Native Workspace Artifacts Inspector (zero fake sample metrics!)
        var latestBuildFile: File? = null
        var latestSecpolFile: File? = null
        var latestIfsFile: File? = null

        fun openFile(f: File?) {
            val path = f?.absolutePath ?: return
            LocalFileSystem.getInstance().refreshAndFindFileByPath(path)?.let { vf ->
                OpenFileDescriptor(project, vf, 0, 0).navigate(true)
            }
        }

        val buildLink = ActionLink("Scanning...") { openFile(latestBuildFile) }
        val buildBadge = JBLabel("—").apply { font = font.deriveFont(11f); foreground = JBColor.GRAY }

        val secpolLink = ActionLink("Scanning...") { openFile(latestSecpolFile) }
        val secpolBadge = JBLabel("—").apply { font = font.deriveFont(11f); foreground = JBColor.GRAY }

        val ifsLink = ActionLink("Scanning...") { openFile(latestIfsFile) }
        val ifsBadge = JBLabel("—").apply { font = font.deriveFont(11f); foreground = JBColor.GRAY }

        fun kvRow(key: String, primary: JComponent, secondary: JComponent): JPanel = JPanel(BorderLayout(6, 2)).apply {
            isOpaque = false
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 40)
            border = BorderFactory.createCompoundBorder(
                JBUI.Borders.customLineBottom(JBColor(Color(235, 238, 242), Color(46, 49, 56))),
                JBUI.Borders.empty(6, 0)
            )
            val left = JPanel(BorderLayout()).apply {
                isOpaque = false
                add(JBLabel(key).apply { foreground = JBColor.GRAY; font = font.deriveFont(11f) }, BorderLayout.NORTH)
                add(primary, BorderLayout.CENTER)
            }
            add(left, BorderLayout.CENTER)
            add(secondary, BorderLayout.EAST)
        }

        val sidePanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(10, 14)
            add(JBLabel("WORKSPACE ARTIFACTS").apply {
                foreground = JBColor.GRAY
                font = font.deriveFont(Font.BOLD, 10f)
                alignmentX = Component.LEFT_ALIGNMENT
            })
            add(Box.createVerticalStrut(6))
            add(kvRow("Buildfile (.build)", buildLink, buildBadge))
            add(kvRow("Security Policy (.secpol)", secpolLink, secpolBadge))
            add(kvRow("Boot Image (.ifs)", ifsLink, ifsBadge))
            add(Box.createVerticalGlue())
        }

        state.onProfileChanged += {
            profileText.text = state.profile.pillLabel()
            emptySubtitle.text = "Target: ${state.profile.pillLabel()} · Zero local SDP footprint"
        }

        state.onAuditUpdated += { snap ->
            latestBuildFile = snap.buildFile
            latestSecpolFile = snap.secpolFile
            latestIfsFile = snap.ifsFile

            buildLink.text = snap.buildFile?.name ?: "No .build found"
            val bErr = snap.breakdown.buildErrors
            val bWarn = snap.breakdown.buildWarnings
            buildBadge.text = if (bErr + bWarn == 0) "Ready" else "${bErr}E · ${bWarn}W"
            buildBadge.foreground = if (bErr > 0) JBColor(Color(198, 40, 40), Color(244, 135, 113)) else JBColor(Color(46, 125, 50), Color(102, 204, 138))

            secpolLink.text = snap.secpolFile?.name ?: "No .secpol found"
            val sErr = snap.breakdown.secpolErrors
            val sWarn = snap.breakdown.secpolWarnings
            secpolBadge.text = when {
                sErr == 0 && sWarn == 0 -> "Verified"
                sErr == 0 -> "${sWarn}W"
                sWarn == 0 -> "${sErr}E"
                else -> "${sErr}E · ${sWarn}W"
            }
            secpolBadge.foreground = when {
                sErr > 0 -> JBColor(Color(198, 40, 40), Color(244, 135, 113))
                sWarn > 0 -> JBColor(Color(180, 115, 0), Color(235, 185, 85))
                else -> JBColor(Color(46, 125, 50), Color(102, 204, 138))
            }

            ifsLink.text = snap.ifsFile?.name ?: "No .ifs found"
            ifsBadge.text = if (snap.ifsFile == null) "—" else {
                val sz = if (snap.ifsSizeBytes >= 1024 * 1024) String.format("%.2f MB", snap.ifsSizeBytes / (1024.0 * 1024.0)) else String.format("%.1f KB", snap.ifsSizeBytes / 1024.0)
                if (snap.ifsValid) "$sz · Valid" else "$sz · Invalid"
            }
            ifsBadge.foreground = if (snap.ifsValid) JBColor(Color(46, 125, 50), Color(102, 204, 138)) else JBColor.GRAY
        }

        val splitter = JBSplitter(false, 0.68f).apply {
            firstComponent = consoleHost
            secondComponent = JBScrollPane(sidePanel).apply {
                border = JBUI.Borders.customLineLeft(JBColor.border())
            }
        }

        root.add(topBar, BorderLayout.NORTH)
        root.add(splitter, BorderLayout.CENTER)
        return root
    }

    // -------------------------------------------------------------------------
    // Tab 1: RT Trace Profiler — Clean Native Empty State + Borderless Toolbar
    // -------------------------------------------------------------------------
    private fun buildTraceProfilerPanel(project: Project): JPanel {
        val root = JPanel(BorderLayout())
        val contentCards = CardLayout()
        val contentHost = JPanel(contentCards)

        val zoomCombo = JComboBox(arrayOf("100%", "200%", "400%")).apply {
            toolTipText = "Timeline horizontal zoom"
        }
        val sourceLabel = JBLabel("No trace loaded").apply { foreground = JBColor.GRAY; font = font.deriveFont(11f) }

        val kpiStrip = JPanel(GridLayout(1, 5, 10, 0)).apply {
            border = BorderFactory.createCompoundBorder(
                JBUI.Borders.customLineBottom(JBColor.border()),
                JBUI.Borders.empty(6, 12)
            )
        }
        fun makeKpi(label: String): Pair<JPanel, JLabel> {
            val v = JLabel("—").apply { font = Font(Font.MONOSPACED, Font.BOLD, 13) }
            val t = JLabel(label).apply { foreground = JBColor.GRAY; font = font.deriveFont(11f) }
            return JPanel(BorderLayout()).apply { add(t, BorderLayout.NORTH); add(v, BorderLayout.CENTER) } to v
        }
        val (p50P, p50V) = makeKpi("P50 Latency")
        val (p95P, p95V) = makeKpi("P95 Latency")
        val (p99P, p99V) = makeKpi("P99 Latency")
        val (jitP, jitV) = makeKpi("Max Jitter")
        val (invP, invV) = makeKpi("Priority Inversions")
        kpiStrip.add(p50P); kpiStrip.add(p95P); kpiStrip.add(p99P); kpiStrip.add(jitP); kpiStrip.add(invP)

        val diagnosisLabel = JBLabel("").apply {
            font = font.deriveFont(12f)
            border = JBUI.Borders.empty(4, 12)
        }
        val jumpToCLink = ActionLink("Jump to C Source →") {
            val basePath = project.basePath ?: return@ActionLink
            val pattern = Regex("""\b(ChannelCreate|MsgSend|MsgReceivePulse|sched_setscheduler)\s*\(""")
            val match = File(basePath).walkTopDown()
                .onEnter { it.name !in setOf(".git", "build", ".idea", "extracted-ifs") }
                .filter { it.isFile && it.extension.lowercase() in setOf("c", "cpp", "cc") }
                .firstNotNullOfOrNull { f ->
                    val lines = runCatching { f.readLines() }.getOrNull() ?: return@firstNotNullOfOrNull null
                    val idx = lines.indexOfFirst { pattern.containsMatchIn(it) }
                    if (idx >= 0) f to idx else null
                } ?: return@ActionLink
            LocalFileSystem.getInstance().findFileByPath(match.first.absolutePath)?.let { vf ->
                OpenFileDescriptor(project, vf, match.second, 0).navigate(true)
            }
        }.apply { isVisible = false }

        fun updateDiagnosis(sp: TraceSpan?) {
            if (sp == null) {
                diagnosisLabel.text = "Click any bar above to inspect thread timing and jump to C IPC source."
                diagnosisLabel.foreground = JBColor.GRAY
                jumpToCLink.isVisible = false
                return
            }
            val dur = sp.endUs - sp.startUs
            if (sp.rootCause != null) {
                diagnosisLabel.text = "<html><b>[${sp.state}] ${sp.threadName} (${dur} us):</b> ${sp.rootCause}</html>"
                diagnosisLabel.foreground = when (sp.state) {
                    ThreadSpanState.PRIORITY_INVERSION -> JBColor(Color(198, 40, 40), Color(244, 135, 113))
                    ThreadSpanState.REPLY_BLOCKED -> JBColor(Color(180, 115, 0), Color(235, 185, 85))
                    else -> JBColor(Color(46, 125, 50), Color(102, 204, 138))
                }
                jumpToCLink.isVisible = sp.state == ThreadSpanState.PRIORITY_INVERSION || sp.state == ThreadSpanState.REPLY_BLOCKED
            } else {
                diagnosisLabel.text = "${sp.threadName} on CPU${sp.cpu} · ${sp.state} · ${sp.startUs} us -> ${sp.endUs} us ($dur us)"
                diagnosisLabel.foreground = JBColor.foreground()
                jumpToCLink.isVisible = false
            }
        }

        val gantt = TraceGanttPanel { sp -> updateDiagnosis(sp) }

        fun renderTrace(trace: TraceSummary) {
            sourceLabel.text = trace.sourceLabel
            p50V.text = "${trace.p50LatencyUs} us"
            p95V.text = "${trace.p95LatencyUs} us"
            p99V.text = "${trace.p99LatencyUs} us"
            jitV.text = "${trace.maxJitterUs} us"
            invV.text = "${trace.inversionCount}"
            invV.foreground = if (trace.inversionCount > 0) {
                JBColor(Color(198, 40, 40), Color(244, 135, 113))
            } else {
                JBColor(Color(46, 125, 50), Color(102, 204, 138))
            }
            gantt.updateTrace(trace)
            updateDiagnosis(
                trace.spans.firstOrNull { it.state == ThreadSpanState.PRIORITY_INVERSION }
                    ?: trace.spans.firstOrNull { it.rootCause != null }
            )
            contentCards.show(contentHost, "TRACE")
        }

        fun openTraceFile() {
            val desc = FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor()
            desc.title = "Open QNX traceprinter Output File"
            val vf = FileChooser.chooseFile(desc, project, null) ?: return
            renderTrace(QnxTraceEngine.parseTraceprinter(String(vf.contentsToByteArray(), Charsets.UTF_8), vf.name))
        }

        val demoGroup = DefaultActionGroup("Demo Samples", true).apply {
            templatePresentation.icon = AllIcons.Actions.Preview
            add(simpleAction("Sample: Priority Inversion (_NTO_CHF_FIXED_PRIORITY)", "Load 10-cycle priority inversion trace", AllIcons.General.Error) {
                renderTrace(QnxTraceEngine.createDemoTrace(withPriorityInversion = true))
            })
            add(simpleAction("Sample: Healthy QNX 8.0 Priority Inheritance", "Load healthy priority inheritance trace", AllIcons.General.InspectionsOK) {
                renderTrace(QnxTraceEngine.createDemoTrace(withPriorityInversion = false))
            })
        }

        val traceGroup = DefaultActionGroup().apply {
            add(simpleAction("Open traceprinter...", "Load real QNX tracelogger/traceprinter log", AllIcons.Actions.MenuOpen) { openTraceFile() })
            add(demoGroup)
        }
        val traceToolbar = ActionManager.getInstance().createActionToolbar("QnxTraceToolbar", traceGroup, true).apply {
            targetComponent = root
        }

        zoomCombo.addActionListener {
            gantt.setZoom(when (zoomCombo.selectedIndex) { 1 -> 2.0; 2 -> 4.0; else -> 1.0 })
        }

        val topBar = JPanel(BorderLayout(8, 0)).apply {
            border = BorderFactory.createCompoundBorder(
                JBUI.Borders.customLineBottom(JBColor.border()),
                JBUI.Borders.empty(2, 8)
            )
            val left = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
                isOpaque = false
                add(traceToolbar.component)
                add(JBLabel("Zoom:").apply { foreground = JBColor.GRAY; font = font.deriveFont(11f) })
                add(zoomCombo)
            }
            add(left, BorderLayout.WEST)
            add(sourceLabel, BorderLayout.EAST)
        }

        fun legendSwatch(c: Color, text: String): JLabel = JLabel("■ $text").apply {
            foreground = c
            font = font.deriveFont(Font.BOLD, 11f)
        }
        val legendRow = JPanel(FlowLayout(FlowLayout.LEFT, 14, 3)).apply {
            border = JBUI.Borders.customLineTop(JBColor.border())
            add(legendSwatch(Color(56, 152, 236), "RUNNING"))
            add(legendSwatch(Color(230, 168, 40), "REPLY-BLOCKED"))
            add(legendSwatch(Color(224, 72, 72), "PRIORITY INVERSION"))
        }
        val diagRow = JPanel(BorderLayout(8, 0)).apply {
            add(diagnosisLabel, BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT, 12, 4)).apply {
                isOpaque = false
                add(jumpToCLink)
            }, BorderLayout.EAST)
        }
        val footer = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.customLineTop(JBColor.border())
            add(diagRow, BorderLayout.CENTER)
            add(legendRow, BorderLayout.SOUTH)
        }

        val traceView = JPanel(BorderLayout()).apply {
            add(kpiStrip, BorderLayout.NORTH)
            add(JBScrollPane(gantt).apply { border = JBUI.Borders.empty() }, BorderLayout.CENTER)
            add(footer, BorderLayout.SOUTH)
        }

        val emptyTrace = JPanel(GridBagLayout()).apply {
            val box = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.Y_AXIS)
                isOpaque = false
                add(JBLabel("No kernel trace loaded").apply {
                    font = font.deriveFont(Font.BOLD, 13f)
                    foreground = JBColor.GRAY
                    alignmentX = Component.CENTER_ALIGNMENT
                })
                add(Box.createVerticalStrut(4))
                add(JBLabel("Open a QNX `traceprinter` output file to inspect P50/P95/P99 latency and priority inversions.").apply {
                    foreground = JBColor.GRAY
                    font = font.deriveFont(12f)
                    alignmentX = Component.CENTER_ALIGNMENT
                })
                add(Box.createVerticalStrut(10))
                val links = JPanel(FlowLayout(FlowLayout.CENTER, 14, 0)).apply {
                    isOpaque = false
                    add(ActionLink("Open traceprinter file...") { openTraceFile() })
                    add(ActionLink("Load Sample: Priority Inversion") {
                        renderTrace(QnxTraceEngine.createDemoTrace(withPriorityInversion = true))
                    })
                }
                add(links)
            }
            add(box)
        }

        contentHost.add(emptyTrace, "EMPTY")
        contentHost.add(traceView, "TRACE")
        contentCards.show(contentHost, "EMPTY")

        root.add(topBar, BorderLayout.NORTH)
        root.add(contentHost, BorderLayout.CENTER)
        return root
    }

    // -------------------------------------------------------------------------
    // Tab 2: Workspace Audit — Native Severity Icons + Exact Status Bar Sync
    // -------------------------------------------------------------------------
    private class AuditTableModel(private var rows: List<QnxDiagnostic>) : AbstractTableModel() {
        private val cols = arrayOf("", "Rule", "File : Line", "Message")
        fun setRows(newRows: List<QnxDiagnostic>) {
            rows = newRows
            fireTableDataChanged()
        }
        fun getAt(idx: Int): QnxDiagnostic? = rows.getOrNull(idx)
        override fun getRowCount(): Int = rows.size
        override fun getColumnCount(): Int = cols.size
        override fun getColumnName(col: Int): String = cols[col]
        override fun getValueAt(row: Int, col: Int): Any {
            val d = rows[row]
            return when (col) {
                0 -> d.severity
                1 -> d.ruleId
                2 -> "${File(d.filePath).name}:${d.line}"
                else -> d.message
            }
        }
    }

    private fun buildWorkspaceAuditPanel(project: Project, state: SharedWorkbenchState): JPanel {
        val root = JPanel(BorderLayout())
        val filterField = SearchTextField(false).apply {
            textEditor.emptyText.text = "Filter diagnostics..."
            preferredSize = Dimension(190, 26)
        }
        val summaryLabel = JBLabel("Scanning workspace...").apply {
            font = font.deriveFont(11f)
            foreground = JBColor.GRAY
        }

        val model = AuditTableModel(emptyList())
        val table = JBTable(model).apply {
            rowHeight = 25
            setShowGrid(false)
            autoResizeMode = JTable.AUTO_RESIZE_LAST_COLUMN
            columnModel.getColumn(0).apply {
                preferredWidth = 28; maxWidth = 30
                cellRenderer = object : DefaultTableCellRenderer() {
                    override fun getTableCellRendererComponent(
                        table: JTable, value: Any?, isSelected: Boolean, hasFocus: Boolean, row: Int, column: Int
                    ): Component {
                        val c = super.getTableCellRendererComponent(table, "", isSelected, hasFocus, row, column) as JLabel
                        c.horizontalAlignment = SwingConstants.CENTER
                        c.icon = when (value as? QnxSeverity) {
                            QnxSeverity.ERROR -> AllIcons.General.Error
                            QnxSeverity.WARNING -> AllIcons.General.Warning
                            else -> AllIcons.General.Information
                        }
                        return c
                    }
                }
            }
            columnModel.getColumn(1).apply { preferredWidth = 115; maxWidth = 135 }
            columnModel.getColumn(2).apply { preferredWidth = 185; maxWidth = 230 }
        }

        var allDiagnostics: List<QnxDiagnostic> = emptyList()

        fun applyFilter() {
            val q = filterField.text.trim().lowercase()
            model.setRows(
                allDiagnostics.filter {
                    q.isEmpty() || it.ruleId.lowercase().contains(q) || it.message.lowercase().contains(q) || it.filePath.lowercase().contains(q)
                }
            )
        }

        filterField.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) = applyFilter()
            override fun removeUpdate(e: DocumentEvent?) = applyFilter()
            override fun changedUpdate(e: DocumentEvent?) = applyFilter()
        })

        table.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                val d = model.getAt(table.selectedRow) ?: return
                LocalFileSystem.getInstance().findFileByPath(d.filePath)?.let { vf ->
                    OpenFileDescriptor(project, vf, (d.line - 1).coerceAtLeast(0), 0).navigate(true)
                }
            }
        })

        fun rescan() {
            val basePath = project.basePath ?: return
            ApplicationManager.getApplication().executeOnPooledThread {
                val base = File(basePath)
                val buildDiags = mutableListOf<QnxDiagnostic>()
                val secpolDirectDiags = mutableListOf<QnxDiagnostic>()
                val cDiags = mutableListOf<QnxDiagnostic>()
                val buildFiles = mutableListOf<File>()
                val secpolFiles = mutableListOf<File>()
                val ifsFiles = mutableListOf<File>()

                base.walkTopDown()
                    .onEnter { it.name !in setOf(".git", ".gradle", "build", ".idea", "node_modules", "extracted-ifs") }
                    .filter { it.isFile }
                    .forEach { f ->
                        when (f.extension.lowercase()) {
                            "build", "bld" -> {
                                buildFiles += f
                                runCatching { f.readText() }.getOrNull()?.let {
                                    buildDiags += QnxBuildAnalyzer.analyze(it, f.absolutePath)
                                }
                            }
                            "secpol" -> {
                                secpolFiles += f
                                runCatching { f.readText() }.getOrNull()?.let {
                                    secpolDirectDiags += QnxSecpolAnalyzer.analyze(it, f.absolutePath)
                                }
                            }
                            "c", "cpp", "cc" -> {
                                runCatching { f.readText() }.getOrNull()?.let {
                                    cDiags += QnxCCppAnalyzer.analyze(it, f.absolutePath)
                                }
                            }
                            "ifs" -> ifsFiles += f
                        }
                    }

                val crossAudit = SecpolInferenceEngine.auditWorkspace(base)
                val secpolAll = secpolDirectDiags + crossAudit.diagnostics
                val combined = buildDiags + secpolAll + cDiags

                val breakdown = WorkspaceAuditBreakdown(
                    buildErrors = buildDiags.count { it.severity == QnxSeverity.ERROR },
                    buildWarnings = buildDiags.count { it.severity == QnxSeverity.WARNING },
                    secpolErrors = secpolAll.count { it.severity == QnxSeverity.ERROR },
                    secpolWarnings = secpolAll.count { it.severity == QnxSeverity.WARNING },
                    cErrors = cDiags.count { it.severity == QnxSeverity.ERROR },
                    cWarnings = cDiags.count { it.severity == QnxSeverity.WARNING },
                    targetArch = state.profile.arch
                )

                val primaryIfs = ifsFiles.firstOrNull { it.name.contains("real") } ?: ifsFiles.firstOrNull { it.name.contains("hardened") } ?: ifsFiles.firstOrNull()
                val ifsValid = primaryIfs?.let {
                    runCatching { QnxIfsParser.parse(it.readBytes(), it.name).checksumValid }.getOrDefault(false)
                } ?: false

                val snap = AuditSnapshot(
                    breakdown = breakdown,
                    buildFile = buildFiles.firstOrNull { it.name.contains("broken") } ?: buildFiles.firstOrNull(),
                    secpolFile = secpolFiles.firstOrNull(),
                    ifsFile = primaryIfs,
                    ifsSizeBytes = primaryIfs?.length() ?: 0L,
                    ifsValid = ifsValid,
                    allDiagnostics = combined
                )

                SwingUtilities.invokeLater {
                    allDiagnostics = combined
                    applyFilter()
                    summaryLabel.text = "Buildfile: ${breakdown.buildErrors}E ${breakdown.buildWarnings}W  ·  " +
                        "Secpol: ${breakdown.secpolErrors}E ${breakdown.secpolWarnings}W  ·  " +
                        "C/C++: ${breakdown.cErrors}E ${breakdown.cWarnings}W"
                    QnxStatusBarWidgetFactory.updateBreakdown(project, breakdown)
                    state.onAuditUpdated.forEach { it(snap) }
                }
            }
        }

        val auditGroup = DefaultActionGroup().apply {
            add(simpleAction("Rescan Workspace", "Re-run QNX 8.0 static & cross-artifact audit", AllIcons.Actions.Refresh) { rescan() })
            add(simpleAction("Export SARIF 2.1.0", "Export diagnostics to qnx8-audit.sarif.json", AllIcons.ToolbarDecorator.Export) {
                val basePath = project.basePath ?: return@simpleAction
                val out = File(basePath, "qnx8-audit.sarif.json")
                out.writeText(SarifExporter.toSarifJson(allDiagnostics, basePath))
                LocalFileSystem.getInstance().refreshAndFindFileByIoFile(out)?.let { vf ->
                    OpenFileDescriptor(project, vf, 0, 0).navigate(true)
                }
            })
        }
        val auditToolbar = ActionManager.getInstance().createActionToolbar("QnxAuditToolbar", auditGroup, true).apply {
            targetComponent = root
        }

        val topBar = JPanel(BorderLayout(8, 0)).apply {
            border = BorderFactory.createCompoundBorder(
                JBUI.Borders.customLineBottom(JBColor.border()),
                JBUI.Borders.empty(2, 8)
            )
            val left = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
                isOpaque = false
                add(auditToolbar.component)
                add(filterField)
            }
            add(left, BorderLayout.WEST)
            add(summaryLabel, BorderLayout.EAST)
        }

        state.onProfileChanged += { rescan() }
        rescan()

        root.add(topBar, BorderLayout.NORTH)
        root.add(JBScrollPane(table).apply { border = JBUI.Borders.empty() }, BorderLayout.CENTER)
        return root
    }
}
