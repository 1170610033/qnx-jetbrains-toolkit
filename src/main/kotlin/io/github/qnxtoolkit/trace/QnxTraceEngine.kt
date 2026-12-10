package io.github.qnxtoolkit.trace

import kotlin.math.ceil

enum class ThreadSpanState {
    RUNNING,
    READY,
    REPLY_BLOCKED,
    PRIORITY_INVERSION
}

data class TraceSpan(
    val cpu: Int,
    val threadName: String,
    val priority: Int,
    val startUs: Long,
    val endUs: Long,
    val state: ThreadSpanState,
    val rootCause: String? = null
)

data class TraceSummary(
    val title: String,
    val sourceLabel: String,
    val eventCount: Int,
    val totalDurationUs: Long,
    val spans: List<TraceSpan>,
    val p50LatencyUs: Long,
    val p95LatencyUs: Long,
    val p99LatencyUs: Long,
    val maxJitterUs: Long,
    val inversionCount: Int
)

/**
 * Parses QNX 8.0 `traceprinter` text streams (produced from `tracelogger` .kev files)
 * and computes real-time scheduling spans, P50/P95/P99 latency, jitter, and priority-inversion diagnostics.
 */
object QnxTraceEngine {
    private val TRACEPRINTER_LINE = Regex(
        """t:(\d+)\s+CPU:(\d+)\s+(THRUNNING|THREADY|THREPLY|THSEND|THCONDVAR)\s+.*?prio:(\d+)(?:.*?name:([a-zA-Z0-9_./-]+))?"""
    )

    fun parseTraceprinter(text: String, title: String = "QNX 8.0 Kernel Trace"): TraceSummary {
        data class RawEvent(val tUs: Long, val cpu: Int, val state: ThreadSpanState, val prio: Int, val name: String)
        val events = mutableListOf<RawEvent>()

        for (line in text.lines()) {
            val m = TRACEPRINTER_LINE.find(line) ?: continue
            val t = m.groupValues[1].toLongOrNull() ?: continue
            val cpu = m.groupValues[2].toIntOrNull() ?: 0
            val stateStr = m.groupValues[3]
            val prio = m.groupValues[4].toIntOrNull() ?: 10
            val name = m.groupValues[5].ifEmpty { "prio-$prio" }
            val st = when (stateStr) {
                "THRUNNING" -> ThreadSpanState.RUNNING
                "THREADY" -> ThreadSpanState.READY
                else -> ThreadSpanState.REPLY_BLOCKED
            }
            events += RawEvent(t, cpu, st, prio, name)
        }

        if (events.size < 2) {
            return createDemoTrace(withPriorityInversion = false)
        }

        val sorted = events.sortedBy { it.tUs }
        val baseT = sorted.first().tUs
        val spans = mutableListOf<TraceSpan>()
        val latencies = mutableListOf<Long>()

        for (i in 0 until sorted.size - 1) {
            val cur = sorted[i]
            val next = sorted[i + 1]
            val dur = (next.tUs - cur.tUs).coerceAtLeast(1)
            val blockedHigh = sorted.firstOrNull {
                it.tUs <= cur.tUs && it.state == ThreadSpanState.REPLY_BLOCKED && it.prio > cur.prio
            }
            val isInversion = cur.state == ThreadSpanState.RUNNING && blockedHigh != null
            val state = if (isInversion) ThreadSpanState.PRIORITY_INVERSION else cur.state
            val cause = if (isInversion && blockedHigh != null) {
                "Priority inversion: '${cur.name}' (P${cur.prio}) ran for $dur us while higher-priority '${blockedHigh.name}' (P${blockedHigh.prio}) was REPLY_BLOCKED."
            } else null
            spans += TraceSpan(cur.cpu, cur.name, cur.prio, cur.tUs - baseT, next.tUs - baseT, state, cause)
            latencies += dur
        }

        return summarize(title, "Loaded file: $title · ${events.size} kernel events", events.size, spans, latencies)
    }

    /**
     * Multi-cycle (10 periods, 18,000 us) QNX 8.0 before/after scenario contrasting
     * `_NTO_CHF_FIXED_PRIORITY` (which disables QNX 8.0 native Priority Inheritance)
     * against default QNX 8.0 Priority Inheritance.
     */
    fun createDemoTrace(withPriorityInversion: Boolean): TraceSummary {
        val spans = mutableListOf<TraceSpan>()
        val latencies = mutableListOf<Long>()
        val cycles = 10
        val periodUs = 1800L

        if (withPriorityInversion) {
            val piCause = "ChannelCreate(_NTO_CHF_FIXED_PRIORITY) disabled QNX 8.0 Priority Inheritance: " +
                "rt_heartbeat (P63) is REPLY_BLOCKED on ipc_server (P10), allowing medium-priority bg_logger_hog (P30) " +
                "to preempt ipc_server. Fix: remove _NTO_CHF_FIXED_PRIORITY from ChannelCreate()."

            for (c in 0 until cycles) {
                val base = c * periodUs
                val stall = if (c % 2 == 0) 1120L else 940L
                val replyEnd = base + 220 + stall + 130

                spans += TraceSpan(0, "rt_heartbeat (P63)", 63, base, base + 120, ThreadSpanState.RUNNING)
                spans += TraceSpan(0, "rt_heartbeat (P63)", 63, base + 120, replyEnd, ThreadSpanState.REPLY_BLOCKED, piCause)
                spans += TraceSpan(0, "ipc_server (P10)", 10, base + 120, base + 220, ThreadSpanState.RUNNING)
                spans += TraceSpan(0, "bg_logger_hog (P30)", 30, base + 220, base + 220 + stall, ThreadSpanState.PRIORITY_INVERSION, piCause)
                spans += TraceSpan(0, "ipc_server (P10)", 10, base + 220 + stall, replyEnd, ThreadSpanState.RUNNING)
                spans += TraceSpan(0, "rt_heartbeat (P63)", 63, replyEnd, replyEnd + 110, ThreadSpanState.RUNNING)

                spans += TraceSpan(1, "io-sock (P21)", 21, base + 80, base + 380, ThreadSpanState.RUNNING)
                spans += TraceSpan(1, "slogger2 (P15)", 15, base + 520, base + 760, ThreadSpanState.RUNNING)

                latencies += (replyEnd - (base + 120))
            }
            return summarize(
                "Broken: _NTO_CHF_FIXED_PRIORITY (Priority Inheritance Disabled)",
                "Sample Trace · 10 cycles (18.0 ms) · Click red bars for root cause",
                spans.size * 2,
                spans,
                latencies
            )
        } else {
            val fixedNote = "QNX 8.0 native Priority Inheritance elevated ipc_server from P10 -> P63 during MsgSend(), preventing preemption by bg_logger_hog (P30)."
            for (c in 0 until cycles) {
                val base = c * periodUs
                val svcDur = 130L + (c % 3) * 8L
                spans += TraceSpan(0, "rt_heartbeat (P63)", 63, base, base + 120, ThreadSpanState.RUNNING)
                spans += TraceSpan(0, "ipc_server (PI->P63)", 63, base + 120, base + 120 + svcDur, ThreadSpanState.RUNNING, fixedNote)
                spans += TraceSpan(0, "rt_heartbeat (P63)", 63, base + 120 + svcDur, base + 220 + svcDur, ThreadSpanState.RUNNING)
                spans += TraceSpan(0, "bg_logger_hog (P30)", 30, base + 220 + svcDur, base + 820 + svcDur, ThreadSpanState.RUNNING)

                spans += TraceSpan(1, "io-sock (P21)", 21, base + 80, base + 380, ThreadSpanState.RUNNING)
                spans += TraceSpan(1, "slogger2 (P15)", 15, base + 520, base + 760, ThreadSpanState.RUNNING)

                latencies += svcDur
            }
            return summarize(
                "Fixed: QNX 8.0 Native Priority Inheritance (Deterministic)",
                "Sample Trace · 10 cycles (18.0 ms) · 0 priority inversions",
                spans.size * 2,
                spans,
                latencies
            )
        }
    }

    private fun summarize(
        title: String,
        sourceLabel: String,
        eventCount: Int,
        spans: List<TraceSpan>,
        latencies: List<Long>
    ): TraceSummary {
        val sortedLat = latencies.sorted()
        fun pct(p: Double): Long {
            if (sortedLat.isEmpty()) return 0
            val idx = (ceil(p * sortedLat.size).toInt() - 1).coerceIn(0, sortedLat.lastIndex)
            return sortedLat[idx]
        }
        val minL = sortedLat.firstOrNull() ?: 0L
        val maxL = sortedLat.lastOrNull() ?: 0L
        val totalDur = spans.maxOfOrNull { it.endUs } ?: 1000L
        val inversions = spans.count { it.state == ThreadSpanState.PRIORITY_INVERSION }
        return TraceSummary(
            title = title,
            sourceLabel = sourceLabel,
            eventCount = eventCount,
            totalDurationUs = totalDur,
            spans = spans,
            p50LatencyUs = pct(0.50),
            p95LatencyUs = pct(0.95),
            p99LatencyUs = pct(0.99),
            maxJitterUs = maxL - minL,
            inversionCount = inversions
        )
    }
}
