package io.github.qnxtoolkit.target

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import java.awt.Dimension
import java.io.File
import javax.swing.JComponent

enum class QnxBuildMode(val label: String) {
    REMOTE_SSH("Remote SSH / Cloud VM"),
    LOCAL_SDP("Local QNX SDP 8.0")
}

data class QnxTargetProfile(
    val name: String = "qnx8-build-vm",
    val mode: QnxBuildMode = QnxBuildMode.REMOTE_SSH,
    val sshHost: String = "ubuntu@qnx8-build-vm",
    val remoteDir: String = "~/qnx-work/qnx8-rt-heartbeat",
    val sdpEnvScript: String = "~/qnx800/qnxsdp-env.sh",
    val arch: String = "x86_64"
) {
    fun pillLabel(): String = when (mode) {
        QnxBuildMode.REMOTE_SSH -> "$name · $arch"
        QnxBuildMode.LOCAL_SDP -> "Local SDP 8.0 · $arch"
    }

    companion object {
        private const val CONFIG_FILE = ".qnx-target.json"

        fun load(projectBasePath: String?): QnxTargetProfile {
            if (projectBasePath == null) return QnxTargetProfile()
            val file = File(projectBasePath, CONFIG_FILE)
            if (!file.isFile) return QnxTargetProfile()
            val text = runCatching { file.readText() }.getOrNull() ?: return QnxTargetProfile()
            fun str(key: String, def: String): String =
                Regex(""""$key"\s*:\s*"([^"]*)"""").find(text)?.groupValues?.get(1) ?: def

            val modeStr = str("mode", QnxBuildMode.REMOTE_SSH.name)
            val mode = runCatching { QnxBuildMode.valueOf(modeStr) }.getOrDefault(QnxBuildMode.REMOTE_SSH)
            return QnxTargetProfile(
                name = str("name", "qnx8-build-vm"),
                mode = mode,
                sshHost = str("sshHost", "ubuntu@qnx8-build-vm"),
                remoteDir = str("remoteDir", "~/qnx-work/qnx8-rt-heartbeat"),
                sdpEnvScript = str("sdpEnvScript", "~/qnx800/qnxsdp-env.sh"),
                arch = str("arch", "x86_64")
            )
        }

        fun save(projectBasePath: String?, profile: QnxTargetProfile) {
            if (projectBasePath == null) return
            val file = File(projectBasePath, CONFIG_FILE)
            fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
            val json = """
                {
                  "name": "${esc(profile.name)}",
                  "mode": "${profile.mode.name}",
                  "sshHost": "${esc(profile.sshHost)}",
                  "remoteDir": "${esc(profile.remoteDir)}",
                  "sdpEnvScript": "${esc(profile.sdpEnvScript)}",
                  "arch": "${esc(profile.arch)}"
                }
            """.trimIndent() + "\n"
            runCatching { file.writeText(json) }
        }
    }
}

/**
 * Native JetBrains FormBuilder configuration dialog for QNX 8.0 target profiles.
 * Replaces cluttered inline toolbar inputs with a clean, version-controllable profile editor.
 */
class QnxTargetConfigDialog(
    private val project: Project,
    initial: QnxTargetProfile
) : DialogWrapper(project) {

    private fun wideField(text: String) = JBTextField(text, 30).apply {
        preferredSize = Dimension(340, 30)
        minimumSize = Dimension(320, 30)
    }

    private val nameField = wideField(initial.name)
    private val modeCombo = ComboBox(QnxBuildMode.entries.map { it.label }.toTypedArray()).apply {
        selectedIndex = if (initial.mode == QnxBuildMode.LOCAL_SDP) 1 else 0
        preferredSize = Dimension(340, 30)
        minimumSize = Dimension(320, 30)
    }
    private val hostField = wideField(initial.sshHost)
    private val remoteDirField = wideField(initial.remoteDir)
    private val sdpEnvField = wideField(initial.sdpEnvScript)
    private val archCombo = ComboBox(arrayOf("x86_64", "aarch64le")).apply {
        selectedItem = initial.arch
        preferredSize = Dimension(340, 30)
        minimumSize = Dimension(320, 30)
    }
    private val saveToFileCheck = JBCheckBox("Persist to project .qnx-target.json", true)

    init {
        title = "Configure QNX 8.0 Target Profile"
        setOKButtonText("Apply Profile")
        init()
        updateFieldStates()
        modeCombo.addActionListener { updateFieldStates() }
    }

    private fun updateFieldStates() {
        val remote = modeCombo.selectedIndex == 0
        hostField.isEnabled = remote
        remoteDirField.isEnabled = remote
    }

    override fun createCenterPanel(): JComponent {
        val panel = FormBuilder.createFormBuilder()
            .setHorizontalGap(12)
            .setVerticalGap(8)
            .addLabeledComponent(JBLabel("Profile name:"), nameField, 1, false)
            .addLabeledComponent(JBLabel("Execution mode:"), modeCombo, 1, false)
            .addSeparator(8)
            .addLabeledComponent(JBLabel("SSH host:"), hostField, 1, false)
            .addLabeledComponent(JBLabel("Remote directory:"), remoteDirField, 1, false)
            .addLabeledComponent(JBLabel("SDP env script:"), sdpEnvField, 1, false)
            .addLabeledComponent(JBLabel("Target arch:"), archCombo, 1, false)
            .addComponentToRightColumn(saveToFileCheck, 8)
            .panel
        panel.border = JBUI.Borders.empty(8, 8)
        panel.preferredSize = Dimension(520, 280)
        return panel
    }

    fun resultProfile(): QnxTargetProfile = QnxTargetProfile(
        name = nameField.text.trim().ifEmpty { "qnx8-target" },
        mode = if (modeCombo.selectedIndex == 1) QnxBuildMode.LOCAL_SDP else QnxBuildMode.REMOTE_SSH,
        sshHost = hostField.text.trim(),
        remoteDir = remoteDirField.text.trim(),
        sdpEnvScript = sdpEnvField.text.trim(),
        arch = archCombo.selectedItem as String
    )

    fun shouldPersist(): Boolean = saveToFileCheck.isSelected
}
