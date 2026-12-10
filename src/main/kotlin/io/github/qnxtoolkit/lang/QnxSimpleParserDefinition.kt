package io.github.qnxtoolkit.lang

import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.extapi.psi.PsiFileBase
import com.intellij.lang.ASTNode
import com.intellij.lang.Language
import com.intellij.lang.ParserDefinition
import com.intellij.lang.PsiParser
import com.intellij.lexer.Lexer
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.psi.FileViewProvider
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.tree.IFileElementType
import com.intellij.psi.tree.TokenSet
import io.github.qnxtoolkit.lang.buildfile.QnxBuildFileType
import io.github.qnxtoolkit.lang.buildfile.QnxBuildLanguage
import io.github.qnxtoolkit.lang.buildfile.QnxBuildLexer
import io.github.qnxtoolkit.lang.buildfile.QnxBuildTokenTypes
import io.github.qnxtoolkit.lang.secpol.QnxSecpolFileType
import io.github.qnxtoolkit.lang.secpol.QnxSecpolLanguage
import io.github.qnxtoolkit.lang.secpol.QnxSecpolLexer
import io.github.qnxtoolkit.lang.secpol.QnxSecpolTokenTypes

class QnxFlatPsiFile(
    viewProvider: FileViewProvider,
    language: Language,
    private val type: FileType
) : PsiFileBase(viewProvider, language) {
    override fun getFileType(): FileType = type
}

private fun flatPsiParser(): PsiParser = PsiParser { root, builder ->
    val rootMarker = builder.mark()
    while (!builder.eof()) {
        builder.advanceLexer()
    }
    rootMarker.done(root)
    builder.treeBuilt
}

class QnxBuildParserDefinition : ParserDefinition {
    companion object {
        val FILE = IFileElementType(QnxBuildLanguage)
    }

    override fun createLexer(project: Project?): Lexer = QnxBuildLexer()
    override fun createParser(project: Project?): PsiParser = flatPsiParser()
    override fun getFileNodeType(): IFileElementType = FILE
    override fun getCommentTokens(): TokenSet = TokenSet.create(QnxBuildTokenTypes.COMMENT)
    override fun getStringLiteralElements(): TokenSet = TokenSet.create(QnxBuildTokenTypes.STRING)
    override fun createElement(node: ASTNode): PsiElement = ASTWrapperPsiElement(node)
    override fun createFile(viewProvider: FileViewProvider): PsiFile =
        QnxFlatPsiFile(viewProvider, QnxBuildLanguage, QnxBuildFileType)
}

class QnxSecpolParserDefinition : ParserDefinition {
    companion object {
        val FILE = IFileElementType(QnxSecpolLanguage)
    }

    override fun createLexer(project: Project?): Lexer = QnxSecpolLexer()
    override fun createParser(project: Project?): PsiParser = flatPsiParser()
    override fun getFileNodeType(): IFileElementType = FILE
    override fun getCommentTokens(): TokenSet = TokenSet.create(QnxSecpolTokenTypes.COMMENT)
    override fun getStringLiteralElements(): TokenSet = TokenSet.EMPTY
    override fun createElement(node: ASTNode): PsiElement = ASTWrapperPsiElement(node)
    override fun createFile(viewProvider: FileViewProvider): PsiFile =
        QnxFlatPsiFile(viewProvider, QnxSecpolLanguage, QnxSecpolFileType)
}
