package io.github.qnxtoolkit.lang.buildfile

import com.intellij.lexer.LexerBase
import com.intellij.psi.tree.IElementType

class QnxBuildLexer : LexerBase() {
    private var buffer: CharSequence = ""
    private var startOffset: Int = 0
    private var endOffset: Int = 0
    private var tokenStart: Int = 0
    private var tokenEnd: Int = 0
    private var tokenType: IElementType? = null

    companion object {
        private val QNX8_KEYWORDS = setOf(
            "procnto-smp-instr", "procnto-smp", "startup-x86", "startup-aarch64",
            "slogger2", "io-sock", "secpolpush", "waitfor", "display_msg",
            "procmgr_symlink", "reopen", "on", "ksh", "sh", "pidin", "slog2info",
            "devc-ser8250", "devc-pty", "pipe", "random", "dumper", "tracelogger",
            "if_up", "ifconfig", "dhcpcd", "sshd", "qconn"
        )

        private val QNX7_DEPRECATED = setOf(
            "io-pkt", "io-pkt-v4", "io-pkt-v4-hc", "io-pkt-v6-hc",
            "slogger", "sloginfo", "devc-con", "aps"
        )

        private val SECTIONS = setOf(".bootstrap", ".script", ".console")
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

        // Whitespace
        if (c.isWhitespace()) {
            var pos = tokenStart + 1
            while (pos < endOffset && buffer[pos].isWhitespace()) pos++
            tokenEnd = pos
            tokenType = QnxBuildTokenTypes.WHITE_SPACE
            return
        }

        // Line comment
        if (c == '#') {
            var pos = tokenStart + 1
            while (pos < endOffset && buffer[pos] != '\n' && buffer[pos] != '\r') pos++
            tokenEnd = pos
            tokenType = QnxBuildTokenTypes.COMMENT
            return
        }

        // Quoted string
        if (c == '"' || c == '\'') {
            val quote = c
            var pos = tokenStart + 1
            while (pos < endOffset && buffer[pos] != quote && buffer[pos] != '\n') {
                if (buffer[pos] == '\\' && pos + 1 < endOffset) pos += 2 else pos++
            }
            if (pos < endOffset && buffer[pos] == quote) pos++
            tokenEnd = pos
            tokenType = QnxBuildTokenTypes.STRING
            return
        }

        // Attribute block [...]
        if (c == '[') {
            var pos = tokenStart + 1
            while (pos < endOffset && buffer[pos] != ']' && buffer[pos] != '\n') pos++
            if (pos < endOffset && buffer[pos] == ']') pos++
            tokenEnd = pos
            tokenType = QnxBuildTokenTypes.ATTRIBUTE
            return
        }

        // Braces / operators
        if (c in charArrayOf('{', '}', '=', '&', ';', '|', '(', ')')) {
            tokenEnd = tokenStart + 1
            tokenType = QnxBuildTokenTypes.OPERATOR
            return
        }

        // Path starting with /
        if (c == '/') {
            var pos = tokenStart + 1
            while (pos < endOffset && !buffer[pos].isWhitespace() && buffer[pos] !in charArrayOf('=', ';', '{', '}', '[', ']', '&', '#')) {
                pos++
            }
            tokenEnd = pos
            tokenType = QnxBuildTokenTypes.PATH
            return
        }

        // Word / section / number / identifier
        var pos = tokenStart + 1
        while (pos < endOffset && !buffer[pos].isWhitespace() && buffer[pos] !in charArrayOf('=', ';', '{', '}', '[', ']', '&', '#', '"', '\'')) {
            pos++
        }
        tokenEnd = pos
        val word = buffer.subSequence(tokenStart, tokenEnd).toString()

        tokenType = when {
            word in SECTIONS -> QnxBuildTokenTypes.SECTION
            word in QNX7_DEPRECATED -> QnxBuildTokenTypes.DEPRECATED
            word in QNX8_KEYWORDS -> QnxBuildTokenTypes.KEYWORD
            word.all { it.isDigit() } || (word.startsWith("0x") && word.length > 2) -> QnxBuildTokenTypes.NUMBER
            else -> QnxBuildTokenTypes.IDENTIFIER
        }
    }
}
