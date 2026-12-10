package io.github.qnxtoolkit.lang.buildfile

import com.intellij.lexer.Lexer
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.HighlighterColors
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.colors.TextAttributesKey.createTextAttributesKey
import com.intellij.openapi.fileTypes.SyntaxHighlighter
import com.intellij.openapi.fileTypes.SyntaxHighlighterBase
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.tree.IElementType

class QnxBuildSyntaxHighlighter : SyntaxHighlighterBase() {
    companion object {
        val COMMENT: TextAttributesKey = createTextAttributesKey("QNX_BUILD_COMMENT", DefaultLanguageHighlighterColors.LINE_COMMENT)
        val ATTRIBUTE: TextAttributesKey = createTextAttributesKey("QNX_BUILD_ATTRIBUTE", DefaultLanguageHighlighterColors.METADATA)
        val SECTION: TextAttributesKey = createTextAttributesKey("QNX_BUILD_SECTION", DefaultLanguageHighlighterColors.CLASS_NAME)
        val KEYWORD: TextAttributesKey = createTextAttributesKey("QNX_BUILD_KEYWORD", DefaultLanguageHighlighterColors.KEYWORD)
        val DEPRECATED: TextAttributesKey = createTextAttributesKey("QNX_BUILD_DEPRECATED", HighlighterColors.BAD_CHARACTER)
        val STRING: TextAttributesKey = createTextAttributesKey("QNX_BUILD_STRING", DefaultLanguageHighlighterColors.STRING)
        val PATH: TextAttributesKey = createTextAttributesKey("QNX_BUILD_PATH", DefaultLanguageHighlighterColors.INSTANCE_FIELD)
        val NUMBER: TextAttributesKey = createTextAttributesKey("QNX_BUILD_NUMBER", DefaultLanguageHighlighterColors.NUMBER)
        val OPERATOR: TextAttributesKey = createTextAttributesKey("QNX_BUILD_OPERATOR", DefaultLanguageHighlighterColors.OPERATION_SIGN)
        val IDENTIFIER: TextAttributesKey = createTextAttributesKey("QNX_BUILD_IDENTIFIER", DefaultLanguageHighlighterColors.IDENTIFIER)
    }

    override fun getHighlightingLexer(): Lexer = QnxBuildLexer()

    override fun getTokenHighlights(tokenType: IElementType): Array<TextAttributesKey> = when (tokenType) {
        QnxBuildTokenTypes.COMMENT -> pack(COMMENT)
        QnxBuildTokenTypes.ATTRIBUTE -> pack(ATTRIBUTE)
        QnxBuildTokenTypes.SECTION -> pack(SECTION)
        QnxBuildTokenTypes.KEYWORD -> pack(KEYWORD)
        QnxBuildTokenTypes.DEPRECATED -> pack(DEPRECATED)
        QnxBuildTokenTypes.STRING -> pack(STRING)
        QnxBuildTokenTypes.PATH -> pack(PATH)
        QnxBuildTokenTypes.NUMBER -> pack(NUMBER)
        QnxBuildTokenTypes.OPERATOR -> pack(OPERATOR)
        QnxBuildTokenTypes.IDENTIFIER -> pack(IDENTIFIER)
        else -> EMPTY
    }
}

class QnxBuildSyntaxHighlighterFactory : SyntaxHighlighterFactory() {
    override fun getSyntaxHighlighter(project: Project?, virtualFile: VirtualFile?): SyntaxHighlighter =
        QnxBuildSyntaxHighlighter()
}
