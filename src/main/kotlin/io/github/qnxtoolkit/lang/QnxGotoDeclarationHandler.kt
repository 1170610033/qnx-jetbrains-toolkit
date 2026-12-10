package io.github.qnxtoolkit.lang

import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import io.github.qnxtoolkit.analysis.SecpolInferenceEngine
import java.io.File

/**
 * Enables native JetBrains Cmd+Click / Go-to-Declaration across QNX 8.0 artifacts:
 *   - `.build` (`on -T rt_heartbeat_t`) -> `.secpol` (`type rt_heartbeat_t;`)
 *   - `.build` (`/proc/boot/rt_heartbeat`) -> `rt_heartbeat.c`
 *   - `.secpol` (`rt_heartbeat_t`) -> `.build` (`on -T rt_heartbeat_t`)
 *   - `.secpol` (`PROCMGR_AID_*` / `/dev/slog2`) -> exact C syscall line in `.c`
 */
class QnxGotoDeclarationHandler : GotoDeclarationHandler {
    override fun getGotoDeclarationTargets(
        sourceElement: PsiElement?,
        offset: Int,
        editor: Editor?
    ): Array<PsiElement>? {
        val elt = sourceElement ?: return null
        val psiFile = elt.containingFile ?: return null
        val vf = psiFile.virtualFile ?: return null
        val ext = vf.extension?.lowercase() ?: return null
        if (ext !in setOf("build", "bld", "secpol")) return null

        val project = elt.project
        val basePath = project.basePath ?: return null
        val baseDir = File(basePath)
        val token = elt.text.trim()
        if (token.length < 3) return null

        val psiManager = PsiManager.getInstance(project)

        fun findPsiAtLine(file: File, lineIndexZeroBased: Int): PsiElement? {
            val targetVf = LocalFileSystem.getInstance().findFileByPath(file.absolutePath) ?: return null
            val targetPsi = psiManager.findFile(targetVf) ?: return null
            val text = targetPsi.text
            var curLine = 0
            var charOffset = 0
            for (line in text.lines()) {
                if (curLine == lineIndexZeroBased) {
                    val firstNonWs = line.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
                    return targetPsi.findElementAt((charOffset + firstNonWs).coerceIn(0, (text.length - 1).coerceAtLeast(0)))
                        ?: targetPsi
                }
                charOffset += line.length + 1
                curLine++
            }
            return targetPsi
        }

        fun searchWorkspace(extensions: Set<String>, pattern: Regex): Array<PsiElement>? {
            val matches = mutableListOf<PsiElement>()
            baseDir.walkTopDown()
                .onEnter { it.name !in setOf(".git", ".gradle", "build", ".idea", "node_modules", "extracted-ifs") }
                .filter { it.isFile && it.extension.lowercase() in extensions }
                .forEach { f ->
                    val lines = runCatching { f.readLines() }.getOrNull() ?: return@forEach
                    val idx = lines.indexOfFirst { pattern.containsMatchIn(it) }
                    if (idx >= 0) {
                        findPsiAtLine(f, idx)?.let { matches += it }
                    }
                }
            return if (matches.isNotEmpty()) matches.toTypedArray() else null
        }

        if (ext in setOf("build", "bld")) {
            // 1. Security type name -> .secpol declaration
            if (token.endsWith("_t")) {
                searchWorkspace(setOf("secpol"), Regex("""^\s*type\s+${Regex.escape(token)}\b"""))?.let { return it }
            }
            // 2. Binary name (e.g. rt_heartbeat or /proc/boot/rt_heartbeat) -> matching .c/.cpp file
            val cleanName = token.substringAfterLast('/').substringBefore('=')
            if (cleanName.length >= 3) {
                val cFile = baseDir.walkTopDown()
                    .onEnter { it.name !in setOf(".git", "build", ".idea", "extracted-ifs") }
                    .firstOrNull { it.isFile && it.extension.lowercase() in setOf("c", "cpp", "cc") && it.nameWithoutExtension == cleanName }
                if (cFile != null) {
                    findPsiAtLine(cFile, 0)?.let { return arrayOf(it) }
                }
            }
        }

        if (ext == "secpol") {
            // 1. QNX 8.0 ability (priority, rlimit, PROCMGR_AID_*) or /dev/... -> exact C syscall or #include line
            val normalizedToken = token.substringBefore(':').removePrefix("PROCMGR_AID_").lowercase()
            val audit = SecpolInferenceEngine.auditWorkspace(baseDir)
            val req = audit.inferredRequirements.firstOrNull {
                it.target == token || it.target == normalizedToken
            }
            if (req != null) {
                findPsiAtLine(File(req.filePath), (req.line - 1).coerceAtLeast(0))?.let { return arrayOf(it) }
            }
            // 2. Security type -> .build `on -T <type>`
            if (token.endsWith("_t")) {
                searchWorkspace(setOf("build", "bld"), Regex("""\bon\s+[^#\n]*?-T\s+${Regex.escape(token)}\b"""))?.let { return it }
            }
        }

        return null
    }
}
