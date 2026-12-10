package io.github.qnxtoolkit.lang.secpol

import com.intellij.icons.AllIcons
import com.intellij.lang.Language
import com.intellij.lexer.Lexer
import com.intellij.lexer.LexerBase
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.colors.TextAttributesKey.createTextAttributesKey
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.fileTypes.SyntaxHighlighter
import com.intellij.openapi.fileTypes.SyntaxHighlighterBase
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import javax.swing.Icon

object QnxSecpolLanguage : Language("QnxSecpol")

object QnxSecpolFileType : LanguageFileType(QnxSecpolLanguage) {
    override fun getName(): String = "QNX Security Policy"
    override fun getDescription(): String = "QNX 8.0 secpol security policy file"
    override fun getDefaultExtension(): String = "secpol"
    override fun getIcon(): Icon = AllIcons.Nodes.SecurityRole
}

class QnxSecpolTokenType(debugName: String) : IElementType(debugName, QnxSecpolLanguage)

object QnxSecpolTokenTypes {
    val COMMENT = QnxSecpolTokenType("COMMENT")
    val KEYWORD = QnxSecpolTokenType("KEYWORD")
    val ABILITY = QnxSecpolTokenType("ABILITY")
    val PATH = QnxSecpolTokenType("PATH")
    val OPERATOR = QnxSecpolTokenType("OPERATOR")
    val IDENTIFIER = QnxSecpolTokenType("IDENTIFIER")
    val WHITE_SPACE = TokenType.WHITE_SPACE
}

class QnxSecpolLexer : LexerBase() {
    private var buffer: CharSequence = ""
    private var startOffset = 0
    private var endOffset = 0
    private var tokenStart = 0
    private var tokenEnd = 0
    private var tokenType: IElementType? = null

    companion object {
        private val KEYWORDS = setOf(
            "type", "allow", "allow_attach", "allow_link", "allow_channel",
            "allow_all", "deny", "self", "ability", "channel", "path",
            "secpol_transition_type", "define", "include", "true", "false"
        )
    }

    override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int) {
        this.buffer = buffer
        this.startOffset = startOffset
        this.endOffset = endOffset
        this.tokenStart = startOffset
        this.tokenEnd = startOffset
        this.tokenType = null
        advance()
    }

    override fun getState(): Int = 0
    override fun getTokenType(): IElementType? = tokenType
    override fun getTokenStart(): Int = tokenStart
    override fun getTokenEnd(): Int = tokenEnd
    override fun getBufferSequence(): CharSequence = buffer
    override fun getBufferEnd(): Int = endOffset

    override fun advance() {
        tokenStart = tokenEnd
        if (tokenStart >= endOffset) {
            tokenType = null
            return
        }

        val c = buffer[tokenStart]
        if (c.isWhitespace()) {
            var pos = tokenStart + 1
            while (pos < endOffset && buffer[pos].isWhitespace()) pos++
            tokenEnd = pos
            tokenType = QnxSecpolTokenTypes.WHITE_SPACE
            return
        }

        if (c == '#') {
            var pos = tokenStart + 1
            while (pos < endOffset && buffer[pos] != '\n' && buffer[pos] != '\r') pos++
            tokenEnd = pos
            tokenType = QnxSecpolTokenTypes.COMMENT
            return
        }

        if (c in charArrayOf('{', '}', ';', ':', ',', '(', ')')) {
            tokenEnd = tokenStart + 1
            tokenType = QnxSecpolTokenTypes.OPERATOR
            return
        }

        if (c == '/') {
            var pos = tokenStart + 1
            while (pos < endOffset && !buffer[pos].isWhitespace() && buffer[pos] !in charArrayOf(';', '{', '}', ',', '#')) {
                pos++
            }
            tokenEnd = pos
            tokenType = QnxSecpolTokenTypes.PATH
            return
        }

        var pos = tokenStart + 1
        while (pos < endOffset && !buffer[pos].isWhitespace() && buffer[pos] !in charArrayOf(';', '{', '}', ':', ',', '(', ')', '#')) {
            pos++
        }
        tokenEnd = pos
        val word = buffer.subSequence(tokenStart, tokenEnd).toString()

        tokenType = when {
            word in KEYWORDS -> QnxSecpolTokenTypes.KEYWORD
            word.startsWith("PROCMGR_AID_") -> QnxSecpolTokenTypes.ABILITY
            else -> QnxSecpolTokenTypes.IDENTIFIER
        }
    }
}

class QnxSecpolSyntaxHighlighter : SyntaxHighlighterBase() {
    companion object {
        val COMMENT: TextAttributesKey = createTextAttributesKey("QNX_SECPOL_COMMENT", DefaultLanguageHighlighterColors.LINE_COMMENT)
        val KEYWORD: TextAttributesKey = createTextAttributesKey("QNX_SECPOL_KEYWORD", DefaultLanguageHighlighterColors.KEYWORD)
        val ABILITY: TextAttributesKey = createTextAttributesKey("QNX_SECPOL_ABILITY", DefaultLanguageHighlighterColors.CONSTANT)
        val PATH: TextAttributesKey = createTextAttributesKey("QNX_SECPOL_PATH", DefaultLanguageHighlighterColors.STRING)
        val OPERATOR: TextAttributesKey = createTextAttributesKey("QNX_SECPOL_OPERATOR", DefaultLanguageHighlighterColors.OPERATION_SIGN)
        val IDENTIFIER: TextAttributesKey = createTextAttributesKey("QNX_SECPOL_IDENTIFIER", DefaultLanguageHighlighterColors.IDENTIFIER)
    }

    override fun getHighlightingLexer(): Lexer = QnxSecpolLexer()

    override fun getTokenHighlights(tokenType: IElementType): Array<TextAttributesKey> = when (tokenType) {
        QnxSecpolTokenTypes.COMMENT -> pack(COMMENT)
        QnxSecpolTokenTypes.KEYWORD -> pack(KEYWORD)
        QnxSecpolTokenTypes.ABILITY -> pack(ABILITY)
        QnxSecpolTokenTypes.PATH -> pack(PATH)
        QnxSecpolTokenTypes.OPERATOR -> pack(OPERATOR)
        QnxSecpolTokenTypes.IDENTIFIER -> pack(IDENTIFIER)
        else -> EMPTY
    }
}

class QnxSecpolSyntaxHighlighterFactory : SyntaxHighlighterFactory() {
    override fun getSyntaxHighlighter(project: Project?, virtualFile: VirtualFile?): SyntaxHighlighter =
        QnxSecpolSyntaxHighlighter()
}
