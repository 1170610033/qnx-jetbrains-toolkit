package io.github.qnxtoolkit.ui

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerProvider
import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiElement
import java.io.File

/**
 * Provides clickable IDE gutter icons linking QNX .build process launches (`on -T <type>`)
 * directly to their `.secpol` security type definitions (`type <type>;`) and vice versa.
 */
class QnxLineMarkerProvider : LineMarkerProvider, DumbAware {
    private val buildTypeRegex = Regex("""\bon\s+-T\s+([A-Za-z0-9_]+)""")
    private val secpolTypeRegex = Regex("""^\s*type\s+([A-Za-z0-9_]+)""")

    override fun getLineMarkerInfo(element: PsiElement): LineMarkerInfo<*>? {
        // IntelliJ Platform requires line markers to be attached strictly to leaf elements
        if (element.firstChild != null) return null

        val psiFile = element.containingFile ?: return null
        val vf = psiFile.virtualFile ?: return null
        val ext = vf.extension?.lowercase() ?: return null
        if (ext !in setOf("build", "bld", "secpol")) return null

        val tokenText = element.text
        if (tokenText.isBlank() || tokenText.length < 2) return null

        val fileText = psiFile.text
        val offset = element.textOffset.coerceIn(0, fileText.length)
        val lineStart = fileText.lastIndexOf('\n', (offset - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
        val lineEnd = fileText.indexOf('\n', offset).let { if (it < 0) fileText.length else it }
        val lineText = fileText.substring(lineStart, lineEnd)

        val basePath = element.project.basePath ?: return null

        if (ext in setOf("build", "bld")) {
            val match = buildTypeRegex.find(lineText) ?: return null
            val typeName = match.groupValues[1]
            if (tokenText != typeName) return null

            return LineMarkerInfo(
                element,
                element.textRange,
                AllIcons.Gutter.ImplementingMethod,
                { "QNX 8.0 Secpol: Jump to 'type $typeName' in .secpol" },
                { _, elt ->
                    jumpToMatch(elt.project, File(basePath), setOf("secpol"), Regex("""^\s*type\s+$typeName\b"""))
                },
                GutterIconRenderer.Alignment.LEFT,
                { "Jump to .secpol type $typeName" }
            )
        }

        if (ext == "secpol") {
            val match = secpolTypeRegex.find(lineText) ?: return null
            val typeName = match.groupValues[1]
            if (tokenText != typeName) return null

            return LineMarkerInfo(
                element,
                element.textRange,
                AllIcons.Gutter.ImplementedMethod,
                { "QNX 8.0 Buildfile: Jump to 'on -T $typeName' launch in .build" },
                { _, elt ->
                    jumpToMatch(elt.project, File(basePath), setOf("build", "bld"), Regex("""\bon\s+-T\s+$typeName\b"""))
                },
                GutterIconRenderer.Alignment.LEFT,
                { "Jump to .build launch for $typeName" }
            )
        }

        return null
    }

    private fun jumpToMatch(
        project: com.intellij.openapi.project.Project,
        rootDir: File,
        extensions: Set<String>,
        pattern: Regex
    ) {
        val target = rootDir.walkTopDown()
            .onEnter { it.name !in setOf(".git", ".gradle", "build", ".idea", "node_modules") }
            .filter { it.isFile && it.extension.lowercase() in extensions }
            .firstNotNullOfOrNull { file ->
                val lines = runCatching { file.readLines() }.getOrNull() ?: return@firstNotNullOfOrNull null
                val idx = lines.indexOfFirst { pattern.containsMatchIn(it) }
                if (idx >= 0) file to idx else null
            } ?: return

        val vf = LocalFileSystem.getInstance().findFileByPath(target.first.absolutePath) ?: return
        OpenFileDescriptor(project, vf, target.second, 0).navigate(true)
    }
}
