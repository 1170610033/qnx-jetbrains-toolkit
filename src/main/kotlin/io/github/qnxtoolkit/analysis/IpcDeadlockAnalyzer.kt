package io.github.qnxtoolkit.analysis

import java.io.File

data class IpcEdge(
    val fromService: String,
    val toService: String,
    val filePath: String,
    val line: Int
)

data class IpcGraphReport(
    val services: Set<String>,
    val edges: List<IpcEdge>,
    val cycles: List<List<String>>,
    val diagnostics: List<QnxDiagnostic>
)

/**
 * Builds a static QNX Neutrino MsgSend() Wait-For Graph across C/C++ files and runs
 * Tarjan's Strongly Connected Components (SCC) algorithm to detect circular synchronous IPC deadlocks.
 */
object IpcDeadlockAnalyzer {
    private val SERVICE_DECL = Regex("""(?:name_attach\s*\([^,]+,\s*"([^"]+)"|resmgr_attach\s*\([^,]+,[^,]+,\s*"([^"]+)"|@qnx-ipc-service\s+([a-zA-Z0-9_./-]+))""")
    private val TARGET_CALL = Regex("""(?:name_open\s*\(\s*"([^"]+)"|@qnx-ipc-target\s+([a-zA-Z0-9_./-]+))""")

    fun analyzeFiles(files: List<Pair<String, String>>): IpcGraphReport {
        val services = mutableSetOf<String>()
        val edges = mutableListOf<IpcEdge>()

        for ((filePath, text) in files) {
            val fileBase = File(filePath).nameWithoutExtension
            var currentService = fileBase
            for (m in SERVICE_DECL.findAll(text)) {
                val svc = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } ?: continue
                currentService = svc
                services += svc
            }
            services += currentService

            val hasMsgSend = text.contains("MsgSend")
            for ((idx, line) in text.lines().withIndex()) {
                val tm = TARGET_CALL.find(line)
                if (tm != null && (hasMsgSend || line.contains("@qnx-ipc-target"))) {
                    val target = tm.groupValues.drop(1).firstOrNull { it.isNotEmpty() } ?: continue
                    services += target
                    edges += IpcEdge(currentService, target, filePath, idx + 1)
                }
            }
        }

        val adj = mutableMapOf<String, MutableList<String>>()
        for (s in services) adj[s] = mutableListOf()
        for (e in edges) adj.getOrPut(e.fromService) { mutableListOf() }.add(e.toService)

        val cycles = findCyclesTarjan(services, adj)
        val diagnostics = cycles.map { cycle ->
            val chain = (cycle + cycle.first()).joinToString(" -> ")
            val firstEdge = edges.firstOrNull { it.fromService in cycle && it.toService in cycle }
            QnxDiagnostic(
                ruleId = "QNX8-IPC-DEADLOCK",
                severity = QnxSeverity.ERROR,
                message = "Circular synchronous MsgSend() Wait-For deadlock cycle detected: $chain",
                line = firstEdge?.line ?: 1,
                startOffset = 0,
                endOffset = 0,
                filePath = firstEdge?.filePath ?: ""
            )
        }

        return IpcGraphReport(services, edges, cycles, diagnostics)
    }

    private fun findCyclesTarjan(nodes: Set<String>, adj: Map<String, List<String>>): List<List<String>> {
        var index = 0
        val indices = mutableMapOf<String, Int>()
        val lowlink = mutableMapOf<String, Int>()
        val onStack = mutableSetOf<String>()
        val stack = ArrayDeque<String>()
        val cycles = mutableListOf<List<String>>()

        fun strongConnect(v: String) {
            indices[v] = index
            lowlink[v] = index
            index++
            stack.addLast(v)
            onStack += v

            for (w in adj[v].orEmpty()) {
                if (w !in indices) {
                    strongConnect(w)
                    lowlink[v] = minOf(lowlink[v]!!, lowlink[w]!!)
                } else if (w in onStack) {
                    lowlink[v] = minOf(lowlink[v]!!, indices[w]!!)
                }
            }

            if (lowlink[v] == indices[v]) {
                val scc = mutableListOf<String>()
                while (true) {
                    val w = stack.removeLast()
                    onStack -= w
                    scc += w
                    if (w == v) break
                }
                if (scc.size > 1 || (scc.size == 1 && v in adj[v].orEmpty())) {
                    cycles += scc.reversed()
                }
            }
        }

        for (v in nodes.sorted()) {
            if (v !in indices) strongConnect(v)
        }
        return cycles
    }
}
