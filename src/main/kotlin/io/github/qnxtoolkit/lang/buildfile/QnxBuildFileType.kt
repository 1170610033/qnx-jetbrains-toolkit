package io.github.qnxtoolkit.lang.buildfile

import com.intellij.icons.AllIcons
import com.intellij.lang.Language
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.psi.tree.IElementType
import javax.swing.Icon

object QnxBuildLanguage : Language("QnxBuildfile")

object QnxBuildFileType : LanguageFileType(QnxBuildLanguage) {
    override fun getName(): String = "QNX Buildfile"
    override fun getDescription(): String = "QNX 8.0 mkifs image buildfile"
    override fun getDefaultExtension(): String = "build"
    override fun getIcon(): Icon = AllIcons.FileTypes.Config
}

class QnxBuildTokenType(debugName: String) : IElementType(debugName, QnxBuildLanguage)

object QnxBuildTokenTypes {
    val COMMENT = QnxBuildTokenType("COMMENT")
    val ATTRIBUTE = QnxBuildTokenType("ATTRIBUTE")
    val SECTION = QnxBuildTokenType("SECTION")
    val KEYWORD = QnxBuildTokenType("KEYWORD")
    val DEPRECATED = QnxBuildTokenType("DEPRECATED")
    val STRING = QnxBuildTokenType("STRING")
    val PATH = QnxBuildTokenType("PATH")
    val NUMBER = QnxBuildTokenType("NUMBER")
    val OPERATOR = QnxBuildTokenType("OPERATOR")
    val IDENTIFIER = QnxBuildTokenType("IDENTIFIER")
    val WHITE_SPACE = com.intellij.psi.TokenType.WHITE_SPACE
}
