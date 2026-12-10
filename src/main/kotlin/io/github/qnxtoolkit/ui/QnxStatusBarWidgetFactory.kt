package io.github.qnxtoolkit.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.openapi.wm.WindowManager
import com.intellij.util.Consumer
import java.awt.Component
import java.awt.event.MouseEvent
import java.util.WeakHashMap

data class WorkspaceAuditBreakdown(
    val buildErrors: Int = 0,
    val buildWarnings: Int = 0,
    val secpolErrors: Int = 0,
    val secpolWarnings: Int = 0,
    val cErrors: Int = 0,
    val cWarnings: Int = 0,
    val targetArch: String = "x86_64"
) {
    val totalErrors: Int get() = buildErrors + secpolErrors + cErrors
    val totalWarnings: Int get() = buildWarnings + secpolWarnings + cWarnings
}

/**
 * Live status bar pill showing target architecture and explicit workspace-scoped audit counts
 * (e.g. "QNX 8.0 (x86_64) · Workspace 5E 3W") so it never looks like a contradiction with single-file counts.
 */
class QnxStatusBarWidgetFactory : StatusBarWidgetFactory {
    companion object {
        const val WIDGET_ID = "QnxToolkitStatusBarWidget"
        private val breakdownByProject = WeakHashMap<Project, WorkspaceAuditBreakdown>()

        fun updateBreakdown(project: Project, breakdown: WorkspaceAuditBreakdown) {
            breakdownByProject[project] = breakdown
            WindowManager.getInstance().getStatusBar(project)?.updateWidget(WIDGET_ID)
        }

        fun getBreakdown(project: Project): WorkspaceAuditBreakdown? = breakdownByProject[project]

        fun getStatus(project: Project): String {
            val b = breakdownByProject[project] ?: return "QNX 8.0"
            return if (b.totalErrors == 0 && b.totalWarnings == 0) {
                "QNX 8.0 (${b.targetArch}) · Clean"
            } else {
                "QNX 8.0 (${b.targetArch}) · Workspace ${b.totalErrors}E ${b.totalWarnings}W"
            }
        }

        fun getTooltip(project: Project): String {
            val b = breakdownByProject[project]
                ?: return "QNX 8.0 Toolkit — Click to open Workspace Audit"
            return "QNX 8.0 Workspace Audit (${b.targetArch}) — " +
                "Buildfile: ${b.buildErrors}E ${b.buildWarnings}W | " +
                "Secpol: ${b.secpolErrors}E ${b.secpolWarnings}W | " +
                "C/C++: ${b.cErrors}E ${b.cWarnings}W (click to inspect)"
        }
    }

    override fun getId(): String = WIDGET_ID
    override fun getDisplayName(): String = "QNX 8.0 Audit Status"
    override fun isAvailable(project: Project): Boolean = true
    override fun createWidget(project: Project): StatusBarWidget = QnxStatusBarWidget(project)
    override fun canBeEnabledOn(statusBar: StatusBar): Boolean = true
}

private class QnxStatusBarWidget(private val project: Project) :
    StatusBarWidget,
    StatusBarWidget.TextPresentation {

    override fun ID(): String = QnxStatusBarWidgetFactory.WIDGET_ID
    override fun getPresentation(): StatusBarWidget.WidgetPresentation = this
    override fun getText(): String = QnxStatusBarWidgetFactory.getStatus(project)
    override fun getAlignment(): Float = Component.CENTER_ALIGNMENT
    override fun getTooltipText(): String = QnxStatusBarWidgetFactory.getTooltip(project)

    override fun getClickConsumer(): Consumer<MouseEvent> = Consumer {
        QnxWorkbenchToolWindowFactory.openTab(project, 2)
    }
}
