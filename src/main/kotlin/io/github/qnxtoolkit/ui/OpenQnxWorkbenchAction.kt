package io.github.qnxtoolkit.ui

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.wm.ToolWindowManager

class OpenQnxWorkbenchAction : AnAction("Open QNX 8.0 Workbench"), DumbAware {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val tw = ToolWindowManager.getInstance(project).getToolWindow("QNX 8.0 Workbench")
        tw?.show(null)
    }
}
