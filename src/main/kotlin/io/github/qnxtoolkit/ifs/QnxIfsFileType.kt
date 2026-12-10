package io.github.qnxtoolkit.ifs

import com.intellij.icons.AllIcons
import com.intellij.openapi.fileTypes.FileType
import javax.swing.Icon

object QnxIfsFileType : FileType {
    override fun getName(): String = "QNX IFS Image"
    override fun getDescription(): String = "QNX Neutrino bootable Image File System (.ifs)"
    override fun getDefaultExtension(): String = "ifs"
    override fun getIcon(): Icon = AllIcons.FileTypes.Archive
    override fun isBinary(): Boolean = true
}
