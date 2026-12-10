package io.github.qnxtoolkit.lang

import com.intellij.lang.documentation.AbstractDocumentationProvider
import com.intellij.psi.PsiElement

/**
 * Provides rich native JetBrains Hover Quick Documentation (mouse hover / F1)
 * for QNX Neutrino 8.0 Buildfile directives, removed QNX 7.x daemons, and Security Policy tokens.
 */
class QnxDocumentationProvider : AbstractDocumentationProvider() {
    private val docs = mapOf(
        "procnto-smp-instr" to DocEntry(
            "QNX 8.0 Instrumented SMP Microkernel",
            "Kernel + Process Manager with kernel event tracing (tracelogger) enabled for real-time scheduling analysis.",
            "Required when capturing <code>.kev</code> traces for the RT Trace Gantt panel."
        ),
        "io-sock" to DocEntry(
            "QNX 8.0 Networking Stack (FreeBSD-based)",
            "Replaces legacy QNX 7.x <code>io-pkt-*</code>. Launch with <code>io-sock -m pci &amp;</code> followed by <code>waitfor /dev/socket 5</code>.",
            "Use <code>sockstat</code> / <code>ifconfig</code> on target to verify interfaces."
        ),
        "io-pkt-v6-hc" to DocEntry(
            "REMOVED in QNX 8.0 — Legacy Network Manager",
            "QNX 8.0 permanently removed <code>io-pkt-v4</code> / <code>io-pkt-v6-hc</code>.",
            "Migrate to <code>io-sock -m pci &amp;</code> and update driver modules accordingly."
        ),
        "slogger2" to DocEntry(
            "QNX 8.0 System Logger (slog2)",
            "Structured high-performance ring-buffer logger replacing legacy <code>slogger</code>.",
            "Always follow with <code>waitfor /dev/slog2 5</code> before launching dependent daemons."
        ),
        "slogger" to DocEntry(
            "REMOVED in QNX 8.0 — Legacy System Logger",
            "Legacy <code>slogger</code> and <code>sloginfo</code> are removed in QNX 8.0.",
            "Replace with <code>slogger2 &amp;</code> and inspect logs with <code>slog2info</code>."
        ),
        "secpolpush" to DocEntry(
            "QNX 8.0 Security Policy Loader",
            "Loads a compiled binary security policy (<code>secpol.bin</code>) into <code>procnto</code> at boot before spawning untrusted services.",
            "Pair with <code>on -T &lt;type&gt;</code> in <code>[+script]</code> for least-privilege execution."
        ),
        "waitfor" to DocEntry(
            "Boot Script Pathname Synchronization",
            "Blocks the IFS boot script until a resource manager registers its pathname (e.g., <code>waitfor /dev/slog2 5</code>).",
            "Prevents race conditions during parallel daemon startup."
        ),
        "aps" to DocEntry(
            "REMOVED in QNX 8.0 — Legacy Adaptive Partitioning",
            "QNX 7.x Adaptive Partitioning (<code>aps</code> / <code>&lt;sys/sched_aps.h&gt;</code>) is removed in QNX 8.0.",
            "Use QNX 8.0 real-time priority scheduling, CPU affinity (<code>ThreadCtl(_NTO_TCTL_RUNMASK)</code>), and Priority Inheritance."
        ),
        "allow_attach" to DocEntry(
            "QNX Secpol Resource Manager Attach Rule",
            "Grants a security type permission to attach a pathname in the QNX namespace via <code>resmgr_attach()</code> (e.g. <code>/dev/qnxide</code>).",
            "Prevents unauthorized processes from hijacking device paths."
        ),
        "type" to DocEntry(
            "QNX Secpol Security Type Declaration",
            "Defines an isolated execution domain referenced by <code>on -T &lt;type&gt;</code> in <code>.build</code> or <code>secpol_transition_type()</code> in C.",
            "Use the gutter icon to jump directly to the matching <code>.build</code> launch line."
        )
    )

    private data class DocEntry(val title: String, val summary: String, val tip: String)

    override fun generateDoc(element: PsiElement?, originalElement: PsiElement?): String? {
        val token = (originalElement ?: element)?.text?.trim() ?: return null
        val entry = docs[token] ?: return null
        return """
            <html><body>
            <h3>${entry.title}</h3>
            <p>${entry.summary}</p>
            <p><b>QNX 8.0 Best Practice:</b> ${entry.tip}</p>
            </body></html>
        """.trimIndent()
    }

    override fun getQuickNavigateInfo(element: PsiElement?, originalElement: PsiElement?): String? {
        val token = (originalElement ?: element)?.text?.trim() ?: return null
        val entry = docs[token] ?: return null
        return "${entry.title} — ${entry.summary.replace(Regex("<[^>]+>"), "")}"
    }
}
