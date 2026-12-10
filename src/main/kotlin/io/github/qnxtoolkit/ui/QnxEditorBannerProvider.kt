package io.github.qnxtoolkit.ui

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import java.io.File
import java.util.function.Function
import javax.swing.JComponent

/**
 * Minimal, context-aware editor banner (1–2 relevant actions for the current file)
 * without duplicating the full 5-tab tool window navigation.
 */
class QnxEditorBannerProvider : EditorNotificationProvider, DumbAware {
    override fun collectNotificationData(
        project: Project,
        file: VirtualFile
    ): Function<in FileEditor, out JComponent?>? {
        val ext = file.extension?.lowercase() ?: return null
        val isBuild = ext in setOf("build", "bld")
        val isSecpol = ext == "secpol"
        val isQnxC = ext in setOf("c", "cpp", "h", "hpp") &&
            project.basePath?.let { base ->
                File(base).listFiles()?.any { it.extension.lowercase() in setOf("build", "bld", "secpol") }
            } == true

        if (!isBuild && !isSecpol && !isQnxC) return null

        return Function {
            EditorNotificationPanel(EditorNotificationPanel.Status.Info).apply {
                when {
                    isBuild -> {
                        text = "QNX 8.0 Buildfile"
                        createActionLabel("Open Live Audit") { QnxWorkbenchToolWindowFactory.openTab(project, 0) }
                        createActionLabel("Secpol Graph") { QnxWorkbenchToolWindowFactory.openTab(project, 1) }
                    }
                    isSecpol -> {
                        text = "QNX 8.0 Security Policy"
                        createActionLabel("View Policy Drift Graph") { QnxWorkbenchToolWindowFactory.openTab(project, 1) }
                    }
                    else -> {
                        text = "QNX 8.0 C/C++ Source"
                        createActionLabel("Open Live Audit") { QnxWorkbenchToolWindowFactory.openTab(project, 0) }
                    }
                }
            }
        }
    }
}
