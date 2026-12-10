package io.github.qnxtoolkit.analysis

object QnxCCppAnalyzer {
    private val APS_API_REGEX = Regex("""\b(SCHED_APS_[A-Z0-9_]+|sched_aps_[a-z0-9_]+)\b""")
    private val FIXED_PRIO_REGEX = Regex("""\b_NTO_CHF_FIXED_PRIORITY\b""")
    private val MSGSEND_REGEX = Regex("""\bMsgSend(?:v|nc|vs)?\s*\(""")
    private val LINUX_ONLY_PATTERNS = listOf(
        Regex("""#\s*include\s*<sys/epoll\.h>""") to "Use POSIX select()/poll() or QNX ionotify() / MsgReceive() pulses instead of <sys/epoll.h>.",
        Regex("""#\s*include\s*<sys/eventfd\.h>""") to "Use QNX pulses (MsgSendPulse / ChannelCreate) instead of Linux eventfd.",
        Regex("""#\s*include\s*<linux/[^>]+>""") to "Linux kernel header is unavailable on QNX 8.0; use QNX <sys/neutrino.h> / POSIX headers.",
        Regex("""\b(epoll_create1?|epoll_ctl|epoll_wait)\s*\(""") to "Linux epoll API is unavailable on QNX 8.0; migrate to QNX MsgReceive/pulse or poll().",
        Regex("""\b(io_uring_setup|io_uring_enter)\s*\(""") to "Linux io_uring is unavailable on QNX 8.0; use QNX asynchronous I/O or resource managers."
    )

    fun analyze(text: String, filePath: String = ""): List<QnxDiagnostic> {
        val diagnostics = mutableListOf<QnxDiagnostic>()
        val lines = text.split("\n")
        val hasTimerTimeout = text.contains("TimerTimeout(")
        var offset = 0

        for ((idx, rawLine) in lines.withIndex()) {
            val lineNum = idx + 1
            val lineStart = offset
            val codeOnly = rawLine.substringBefore("//")

            for (m in APS_API_REGEX.findAll(codeOnly)) {
                diagnostics += QnxDiagnostic(
                    ruleId = "QNX8-C-001",
                    severity = QnxSeverity.ERROR,
                    message = "Legacy QNX 7.x APS API '${m.value}' was removed in QNX 8.0. Migrate to QNX 8.0 constant-time scheduling or SCHED_SPORADIC.",
                    line = lineNum,
                    startOffset = lineStart + m.range.first,
                    endOffset = lineStart + m.range.last + 1,
                    filePath = filePath
                )
            }

            for (m in FIXED_PRIO_REGEX.findAll(codeOnly)) {
                diagnostics += QnxDiagnostic(
                    ruleId = "QNX8-C-002",
                    severity = QnxSeverity.ERROR,
                    message = "'_NTO_CHF_FIXED_PRIORITY' disables QNX Neutrino priority inheritance on this channel and risks priority inversion.",
                    line = lineNum,
                    startOffset = lineStart + m.range.first,
                    endOffset = lineStart + m.range.last + 1,
                    filePath = filePath
                )
            }

            if (!hasTimerTimeout) {
                for (m in MSGSEND_REGEX.findAll(codeOnly)) {
                    diagnostics += QnxDiagnostic(
                        ruleId = "QNX8-C-003",
                        severity = QnxSeverity.WARNING,
                        message = "Synchronous MsgSend() without TimerTimeout() in this file can block a real-time thread indefinitely if the server stalls.",
                        line = lineNum,
                        startOffset = lineStart + m.range.first,
                        endOffset = lineStart + m.range.last + 1,
                        filePath = filePath
                    )
                }
            }

            for ((regex, hint) in LINUX_ONLY_PATTERNS) {
                for (m in regex.findAll(codeOnly)) {
                    diagnostics += QnxDiagnostic(
                        ruleId = "QNX8-PORT-001",
                        severity = QnxSeverity.ERROR,
                        message = "Linux-only API detected: $hint",
                        line = lineNum,
                        startOffset = lineStart + m.range.first,
                        endOffset = lineStart + m.range.last + 1,
                        filePath = filePath
                    )
                }
            }

            offset += rawLine.length + 1
        }

        return diagnostics
    }
}
