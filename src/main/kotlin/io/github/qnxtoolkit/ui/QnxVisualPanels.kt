package io.github.qnxtoolkit.ui

import com.intellij.ui.JBColor
import io.github.qnxtoolkit.analysis.CapabilityStatus
import io.github.qnxtoolkit.analysis.CrossArtifactAuditResult
import io.github.qnxtoolkit.trace.ThreadSpanState
import io.github.qnxtoolkit.trace.TraceSpan
import io.github.qnxtoolkit.trace.TraceSummary
import java.awt.*
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.CubicCurve2D
import java.io.File
import javax.swing.JPanel
import javax.swing.ToolTipManager
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/**
 * Responsive, Fit-to-View Graphics2D panel visualizing cross-artifact QNX 8.0 policy bindings:
 * .build (on -T type) -> .secpol (type_t) -> PROCMGR_AID_* Abilities, /dev/... Paths & allow_link IPC.
 * Distinguishes Verified, Library-Implicit (libslog2/libc), Missing (EPERM), and Review (Unseen).
 */
class SecpolGraphPanel(
    private val onNodeClick: (filePath: String, line: Int) -> Unit = { _, _ -> }
) : JPanel() {
    private var audit: CrossArtifactAuditResult? = null
    private data class NodeHit(val rect: Rectangle, val tooltip: String, val filePath: String?, val line: Int)
    private val hits = mutableListOf<NodeHit>()

    init {
        preferredSize = Dimension(460, 240)
        background = JBColor(Color(248, 249, 251), Color(30, 32, 36))
        ToolTipManager.sharedInstance().registerComponent(this)
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                val hit = hits.firstOrNull { it.rect.contains(e.point) } ?: return
                val path = hit.filePath
                if (!path.isNullOrEmpty()) onNodeClick(path, hit.line)
            }
        })
        addMouseMotionListener(object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                val hit = hits.firstOrNull { it.rect.contains(e.point) }
                cursor = if (hit?.filePath != null) Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) else Cursor.getDefaultCursor()
            }
        })
    }

    fun updateAudit(result: CrossArtifactAuditResult) {
        this.audit = result
        preferredSize = Dimension(460, (result.items.size * 42 + 86).coerceAtLeast(220))
        revalidate()
        repaint()
    }

    override fun getToolTipText(event: MouseEvent): String? =
        hits.firstOrNull { it.rect.contains(event.point) }?.tooltip

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val g2 = g as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        hits.clear()

        val textPrimary = JBColor(Color(30, 34, 42), Color(235, 238, 244))
        val textSecondary = JBColor(Color(100, 108, 122), Color(165, 175, 190))
        val nodeBg = JBColor(Color(255, 255, 255), Color(43, 46, 52))

        val res = audit
        if (res == null) {
            g2.color = textSecondary
            g2.font = Font(Font.SANS_SERIF, Font.PLAIN, 12)
            g2.drawString("Analyzing .build <-> .secpol <-> C/C++ capability graph...", 16, 40)
            return
        }

        val pad = 12
        val availW = (width - pad * 2).coerceAtLeast(380)
        val gap = (availW * 0.045).toInt().coerceIn(14, 30)
        val col1W = (availW * 0.24).toInt().coerceIn(105, 160)
        val col2W = (availW * 0.24).toInt().coerceIn(105, 160)
        val col3W = (availW - col1W - col2W - gap * 2).coerceAtLeast(155)

        val buildX = pad
        val typeX = buildX + col1W + gap
        val targetX = typeX + col2W + gap

        drawLegend(g2, pad, 19, textSecondary)

        val primaryType = res.buildTypeBindings.keys.firstOrNull()
            ?: res.declaredTypes.keys.firstOrNull()
            ?: "app_service_t"

        val topOffset = 40
        val rowHeight = 38
        val contentHeight = (res.items.size * rowHeight).coerceAtLeast(100)
        val centerY = topOffset + contentHeight / 2

        // Column 1: .build binding node
        val buildBinding = res.buildTypeBindings[primaryType]
        val buildRect = Rectangle(buildX, centerY - 24, col1W, 48)
        drawNode(g2, buildRect, "mkifs .build", "on -T $primaryType", Color(65, 130, 220), nodeBg, textPrimary, textSecondary)
        hits += NodeHit(
            buildRect,
            if (buildBinding != null) "<html><b>.build binding</b><br>${File(buildBinding.first).name}:${buildBinding.second}<br><i>Click to jump</i></html>"
            else "No 'on -T $primaryType' found in .build",
            buildBinding?.first,
            buildBinding?.second ?: 1
        )

        // Column 2: .secpol type node
        val typeDeclared = primaryType in res.declaredTypes
        val typeColor = if (typeDeclared) Color(52, 168, 83) else Color(220, 68, 55)
        val typeRect = Rectangle(typeX, centerY - 24, col2W, 48)
        drawNode(g2, typeRect, "secpol type", primaryType, typeColor, nodeBg, textPrimary, textSecondary)
        drawCurve(g2, buildRect.x + buildRect.width, centerY, typeRect.x, centerY, typeColor)
        hits += NodeHit(
            typeRect,
            "<html><b>Security Type:</b> $primaryType<br>${if (typeDeclared) "Declared in .secpol" else "MISSING declaration"}</html>",
            res.declaredTypes[primaryType],
            1
        )

        // Column 3: Abilities, Attach Paths & IPC Links
        for ((i, item) in res.items.withIndex()) {
            val y = topOffset + i * rowHeight
            val (color, badge) = when (item.status) {
                CapabilityStatus.VERIFIED -> Color(52, 168, 83) to "OK"
                CapabilityStatus.LIB_IMPLICIT -> Color(56, 152, 236) to "LIB"
                CapabilityStatus.MISSING -> Color(220, 68, 55) to "MISSING"
                CapabilityStatus.REVIEW -> Color(225, 160, 30) to "REVIEW"
            }

            val label = if (item.kind == "LINK") "link -> ${item.target}" else item.target
            val rect = Rectangle(targetX, y, col3W, 29)
            drawTargetNode(g2, rect, label, badge, color, nodeBg, textPrimary)
            drawCurve(g2, typeRect.x + typeRect.width, centerY, rect.x, y + 14, color)

            val tip = "<html><b>$label</b> (${item.status.name})<br>${item.detail}<br><i>Click to jump to source</i></html>"
            hits += NodeHit(rect, tip, item.sourceFile, item.sourceLine)
        }
    }

    private fun drawLegend(g2: Graphics2D, x: Int, y: Int, textColor: Color) {
        val items = listOf(
            Color(52, 168, 83) to "OK",
            Color(56, 152, 236) to "LIB (Implicit)",
            Color(220, 68, 55) to "MISSING",
            Color(225, 160, 30) to "REVIEW"
        )
        var cx = x
        g2.font = Font(Font.SANS_SERIF, Font.PLAIN, 10)
        for ((color, label) in items) {
            g2.color = color
            g2.fillOval(cx, y - 8, 7, 7)
            g2.color = textColor
            g2.drawString(label, cx + 10, y)
            cx += 10 + g2.fontMetrics.stringWidth(label) + 12
        }
    }

    private fun ellipsize(g2: Graphics2D, text: String, maxWidth: Int): String {
        if (g2.fontMetrics.stringWidth(text) <= maxWidth) return text
        var end = text.length
        while (end > 3 && g2.fontMetrics.stringWidth(text.substring(0, end) + "…") > maxWidth) end--
        return text.substring(0, end) + "…"
    }

    private fun drawNode(
        g2: Graphics2D, r: Rectangle, title: String, subtitle: String,
        border: Color, bg: Color, textPrimary: Color, textSecondary: Color
    ) {
        g2.color = bg
        g2.fillRoundRect(r.x, r.y, r.width, r.height, 8, 8)
        g2.color = border
        g2.stroke = BasicStroke(1.5f)
        g2.drawRoundRect(r.x, r.y, r.width, r.height, 8, 8)

        val innerW = (r.width - 14).coerceAtLeast(36)
        g2.color = textPrimary
        g2.font = Font(Font.MONOSPACED, Font.BOLD, 11)
        g2.drawString(ellipsize(g2, title, innerW), r.x + 7, r.y + 18)
        g2.color = textSecondary
        g2.font = Font(Font.MONOSPACED, Font.PLAIN, 11)
        g2.drawString(ellipsize(g2, subtitle, innerW), r.x + 7, r.y + 35)
    }

    private fun drawTargetNode(
        g2: Graphics2D, r: Rectangle, target: String, badge: String,
        accent: Color, bg: Color, textPrimary: Color
    ) {
        g2.color = bg
        g2.fillRoundRect(r.x, r.y, r.width, r.height, 8, 8)
        g2.color = accent
        g2.stroke = BasicStroke(1.4f)
        g2.drawRoundRect(r.x, r.y, r.width, r.height, 8, 8)

        g2.font = Font(Font.SANS_SERIF, Font.BOLD, 9)
        val bw = g2.fontMetrics.stringWidth(badge) + 10
        val bx = r.x + r.width - bw - 5
        g2.color = accent
        g2.fillRoundRect(bx, r.y + 5, bw, 18, 5, 5)
        g2.color = Color.WHITE
        g2.drawString(badge, bx + 5, r.y + 17)

        val textMaxW = (r.width - bw - 16).coerceAtLeast(40)
        g2.color = textPrimary
        g2.font = Font(Font.MONOSPACED, Font.PLAIN, 11)
        g2.drawString(ellipsize(g2, target, textMaxW), r.x + 7, r.y + 18)
    }

    private fun drawCurve(g2: Graphics2D, x1: Int, y1: Int, x2: Int, y2: Int, color: Color) {
        g2.color = color
        g2.stroke = BasicStroke(1.4f)
        val midX = (x1 + x2) / 2.0
        g2.draw(CubicCurve2D.Double(x1.toDouble(), y1.toDouble(), midX, y1.toDouble(), midX, y2.toDouble(), x2.toDouble(), y2.toDouble()))
        g2.fillOval(x2 - 4, y2 - 3, 6, 6)
    }
}

/**
 * Interactive Multi-Core QNX 8.0 Real-Time Scheduling Gantt Timeline:
 * - Dynamic leftMargin so thread labels NEVER collide with 0us
 * - Clean human-rounded time-axis ticks (e.g. 0ms, 3ms, 6ms, 9ms...)
 * - Horizontal zoom & clickable spans firing root-cause diagnostics
 */
class TraceGanttPanel(
    private val onSpanSelected: (TraceSpan) -> Unit = {}
) : JPanel() {
    private var summary: TraceSummary? = null
    private var zoomFactor: Double = 1.0
    private var selectedSpan: TraceSpan? = null
    private data class HitBox(val rect: Rectangle, val span: TraceSpan)
    private val hitBoxes = mutableListOf<HitBox>()

    init {
        preferredSize = Dimension(860, 180)
        background = JBColor(Color(248, 249, 251), Color(26, 28, 32))
        ToolTipManager.sharedInstance().registerComponent(this)
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                val hit = hitBoxes.firstOrNull { it.rect.contains(e.point) } ?: return
                selectedSpan = hit.span
                onSpanSelected(hit.span)
                repaint()
            }
        })
        addMouseMotionListener(object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                val hit = hitBoxes.firstOrNull { it.rect.contains(e.point) }
                cursor = if (hit != null) Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) else Cursor.getDefaultCursor()
            }
        })
    }

    fun updateTrace(trace: TraceSummary?) {
        this.summary = trace
        this.selectedSpan = trace?.spans?.firstOrNull { it.state == ThreadSpanState.PRIORITY_INVERSION }
        updatePreferredSize()
        repaint()
    }

    fun setZoom(factor: Double) {
        this.zoomFactor = factor.coerceIn(1.0, 4.0)
        updatePreferredSize()
        repaint()
    }

    private fun updatePreferredSize() {
        val trace = summary
        if (trace == null) {
            preferredSize = Dimension(800, 150)
            revalidate()
            return
        }
        val lanes = trace.spans.map { "CPU${it.cpu} ${it.threadName}" }.distinct().size
        val w = (860 * zoomFactor).toInt()
        val h = (lanes * 34 + 42).coerceAtLeast(150)
        preferredSize = Dimension(w, h)
        revalidate()
    }

    override fun getToolTipText(event: MouseEvent): String? {
        val hit = hitBoxes.firstOrNull { it.rect.contains(event.point) } ?: return null
        val sp = hit.span
        val dur = sp.endUs - sp.startUs
        val hint = if (sp.rootCause != null) "<br><i>Click bar for QNX 8.0 root-cause diagnosis & C source jump</i>" else ""
        return "<html><b>${sp.threadName}</b> (CPU${sp.cpu}, prio ${sp.priority})<br>" +
            "State: <b>${sp.state}</b> · ${sp.startUs} us -> ${sp.endUs} us (<b>$dur us</b>)$hint</html>"
    }

    private fun niceStepUs(totalUs: Long, targetTicks: Int): Long {
        val raw = (totalUs.toDouble() / targetTicks.coerceAtLeast(2)).coerceAtLeast(1.0)
        val exp = floor(log10(raw))
        val mag = 10.0.pow(exp)
        val norm = raw / mag
        val nice = when {
            norm <= 1.0 -> 1.0
            norm <= 2.0 -> 2.0
            norm <= 3.0 -> 3.0
            norm <= 5.0 -> 5.0
            else -> 10.0
        }
        return (nice * mag).toLong().coerceAtLeast(1L)
    }

    private fun formatTimeTick(us: Long, useMs: Boolean): String {
        if (!useMs) return "${us}us"
        return if (us % 1000L == 0L) "${us / 1000L}ms" else String.format("%.1fms", us / 1000.0)
    }

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val g2 = g as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        hitBoxes.clear()

        val textPrimary = JBColor(Color(35, 40, 48), Color(210, 216, 226))
        val textMuted = JBColor(Color(110, 118, 130), Color(135, 143, 156))
        val laneBg = JBColor(Color(235, 238, 243), Color(38, 41, 48))
        val gridColor = JBColor(Color(215, 220, 228), Color(55, 59, 68))

        val trace = summary
        if (trace == null) {
            g2.color = textMuted
            g2.font = Font(Font.SANS_SERIF, Font.PLAIN, 13)
            val msg = "No kernel trace loaded — click 'Open traceprinter...' or pull live trace from Target."
            val mw = g2.fontMetrics.stringWidth(msg)
            g2.drawString(msg, ((width - mw) / 2).coerceAtLeast(16), (height / 2).coerceAtLeast(40))
            return
        }

        val lanes = trace.spans.map { "CPU${it.cpu} ${it.threadName}" }.distinct()

        g2.font = Font(Font.MONOSPACED, Font.PLAIN, 11)
        val maxLabelW = lanes.maxOfOrNull { g2.fontMetrics.stringWidth(it) } ?: 140
        val leftMargin = (maxLabelW + 28).coerceIn(170, 240)
        val rightMargin = 28
        val topMargin = 24
        val plotW = (width - leftMargin - rightMargin).coerceAtLeast(300)
        val rawTotalUs = trace.totalDurationUs.coerceAtLeast(1L)

        val targetTicks = (6 * zoomFactor).toInt().coerceIn(5, 14)
        val stepUs = niceStepUs(rawTotalUs, targetTicks)
        val axisMaxUs = (ceil(rawTotalUs.toDouble() / stepUs).toLong() * stepUs).coerceAtLeast(stepUs)
        val useMs = axisMaxUs >= 5000L

        val laneH = 24
        val laneGap = 10
        val plotBottom = topMargin + lanes.size * (laneH + laneGap)

        // Clean integer-rounded time axis gridlines
        g2.font = Font(Font.MONOSPACED, Font.PLAIN, 10)
        var t = 0L
        while (t <= axisMaxUs) {
            val frac = t.toDouble() / axisMaxUs
            val gx = leftMargin + (frac * plotW).toInt()
            g2.color = gridColor
            g2.drawLine(gx, topMargin - 4, gx, plotBottom)
            g2.color = textMuted
            val label = formatTimeTick(t, useMs)
            g2.drawString(label, gx - g2.fontMetrics.stringWidth(label) / 2, topMargin - 8)
            t += stepUs
        }

        // Lanes & Spans
        for ((idx, laneName) in lanes.withIndex()) {
            val y = topMargin + idx * (laneH + laneGap)
            g2.color = laneBg
            g2.fillRoundRect(leftMargin, y, plotW, laneH, 4, 4)

            g2.color = textPrimary
            g2.font = Font(Font.MONOSPACED, Font.PLAIN, 11)
            g2.drawString(laneName, 12, y + 16)

            val laneSpans = trace.spans.filter { "CPU${it.cpu} ${it.threadName}" == laneName }
            for (sp in laneSpans) {
                val x1 = leftMargin + ((sp.startUs.toDouble() / axisMaxUs) * plotW).toInt()
                val x2 = leftMargin + ((sp.endUs.toDouble() / axisMaxUs) * plotW).toInt()
                val w = (x2 - x1).coerceAtLeast(4)
                val rect = Rectangle(x1, y + 2, w, laneH - 4)
                hitBoxes += HitBox(rect, sp)

                g2.color = when (sp.state) {
                    ThreadSpanState.RUNNING -> Color(56, 152, 236)
                    ThreadSpanState.READY -> Color(140, 148, 160)
                    ThreadSpanState.REPLY_BLOCKED -> Color(230, 168, 40)
                    ThreadSpanState.PRIORITY_INVERSION -> Color(224, 72, 72)
                }
                g2.fillRoundRect(rect.x, rect.y, rect.width, rect.height, 4, 4)
                if (sp == selectedSpan) {
                    g2.color = Color.WHITE
                    g2.stroke = BasicStroke(1.6f)
                    g2.drawRoundRect(rect.x, rect.y, rect.width, rect.height, 4, 4)
                }
            }
        }
    }
}
