package dev.panoterm.term

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Box drawing (U+2500–257F), block elements (U+2580–259F) and the common powerline triangles
 * drawn as shapes filling the cell, like xterm.js's custom glyphs: font glyphs leave gaps
 * between rows and columns, so tables and Claude Code's borders would look broken.
 */
internal object BoxDrawing {
    fun handles(cp: Int) = cp in 0x2500..0x259F || cp in 0xE0B0..0xE0B3

    // Arms per character: up, right, down, left — 0 none, 1 light, 2 heavy, 3 double.
    private val ARMS: Map<Int, String> = buildMap {
        fun a(cp: Int, s: String) = put(cp, s)
        a(0x2500, "0101"); a(0x2501, "0202"); a(0x2502, "1010"); a(0x2503, "2020")
        a(0x250C, "0110"); a(0x250D, "0210"); a(0x250E, "0120"); a(0x250F, "0220")
        a(0x2510, "0011"); a(0x2511, "0012"); a(0x2512, "0021"); a(0x2513, "0022")
        a(0x2514, "1100"); a(0x2515, "1200"); a(0x2516, "2100"); a(0x2517, "2200")
        a(0x2518, "1001"); a(0x2519, "1002"); a(0x251A, "2001"); a(0x251B, "2002")
        a(0x251C, "1110"); a(0x251D, "1210"); a(0x251E, "2110"); a(0x251F, "1120")
        a(0x2520, "2120"); a(0x2521, "2210"); a(0x2522, "1220"); a(0x2523, "2220")
        a(0x2524, "1011"); a(0x2525, "1012"); a(0x2526, "2011"); a(0x2527, "1021")
        a(0x2528, "2021"); a(0x2529, "2012"); a(0x252A, "1022"); a(0x252B, "2022")
        a(0x252C, "0111"); a(0x252D, "0112"); a(0x252E, "0211"); a(0x252F, "0212")
        a(0x2530, "0121"); a(0x2531, "0122"); a(0x2532, "0221"); a(0x2533, "0222")
        a(0x2534, "1101"); a(0x2535, "1102"); a(0x2536, "1201"); a(0x2537, "1202")
        a(0x2538, "2101"); a(0x2539, "2102"); a(0x253A, "2201"); a(0x253B, "2202")
        a(0x253C, "1111"); a(0x253D, "1112"); a(0x253E, "1211"); a(0x253F, "1212")
        a(0x2540, "2111"); a(0x2541, "1121"); a(0x2542, "2121"); a(0x2543, "2112")
        a(0x2544, "2211"); a(0x2545, "1122"); a(0x2546, "1221"); a(0x2547, "2212")
        a(0x2548, "1222"); a(0x2549, "2122"); a(0x254A, "2221"); a(0x254B, "2222")
        a(0x2550, "0303"); a(0x2551, "3030")
        a(0x2552, "0310"); a(0x2553, "0130"); a(0x2554, "0330")
        a(0x2555, "0013"); a(0x2556, "0031"); a(0x2557, "0033")
        a(0x2558, "1300"); a(0x2559, "3100"); a(0x255A, "3300")
        a(0x255B, "1003"); a(0x255C, "3001"); a(0x255D, "3003")
        a(0x255E, "1310"); a(0x255F, "3130"); a(0x2560, "3330")
        a(0x2561, "1013"); a(0x2562, "3031"); a(0x2563, "3033")
        a(0x2564, "0313"); a(0x2565, "0131"); a(0x2566, "0333")
        a(0x2567, "1303"); a(0x2568, "3101"); a(0x2569, "3303")
        a(0x256A, "1313"); a(0x256B, "3131"); a(0x256C, "3333")
        a(0x2574, "0001"); a(0x2575, "1000"); a(0x2576, "0100"); a(0x2577, "0010")
        a(0x2578, "0002"); a(0x2579, "2000"); a(0x257A, "0200"); a(0x257B, "0020")
        a(0x257C, "0201"); a(0x257D, "1020"); a(0x257E, "0102"); a(0x257F, "2010")
    }

    // Dashed lines: (horizontal?, heavy?, dashes)
    private val DASHED: Map<Int, Triple<Boolean, Boolean, Int>> = mapOf(
        0x2504 to Triple(true, false, 3), 0x2505 to Triple(true, true, 3),
        0x2506 to Triple(false, false, 3), 0x2507 to Triple(false, true, 3),
        0x2508 to Triple(true, false, 4), 0x2509 to Triple(true, true, 4),
        0x250A to Triple(false, false, 4), 0x250B to Triple(false, true, 4),
        0x254C to Triple(true, false, 2), 0x254D to Triple(true, true, 2),
        0x254E to Triple(false, false, 2), 0x254F to Triple(false, true, 2),
    )

    private val path = Path()
    private val rect = RectF()

    /**
     * Draws [cp] into the cell box ([x], [y], [w] × [h]) with [paint]'s color. [light]: the
     * light line thickness in pixels. Returns false if [cp] is not one of ours.
     */
    fun draw(c: Canvas, cp: Int, x: Float, y: Float, w: Float, h: Float, light: Float, paint: Paint): Boolean {
        val saveStyle = paint.style
        val saveStroke = paint.strokeWidth
        val saveAlpha = paint.alpha
        paint.style = Paint.Style.FILL
        try {
            ARMS[cp]?.let { drawArms(c, it, x, y, w, h, light, paint); return true }
            DASHED[cp]?.let { (horiz, heavy, n) -> drawDashed(c, horiz, if (heavy) light * 2 else light, n, x, y, w, h, paint); return true }
            when (cp) {
                in 0x256D..0x2570 -> { drawArc(c, cp, x, y, w, h, light, paint); return true }
                0x2571, 0x2572, 0x2573 -> {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = light
                    paint.isAntiAlias = true
                    if (cp != 0x2572) c.drawLine(x + w, y, x, y + h, paint)
                    if (cp != 0x2571) c.drawLine(x, y, x + w, y + h, paint)
                    return true
                }
                in 0x2580..0x259F -> { drawBlock(c, cp, x, y, w, h, paint); paint.alpha = saveAlpha; return true }
                in 0xE0B0..0xE0B3 -> { drawPowerline(c, cp, x, y, w, h, light, paint); return true }
            }
            return false
        } finally {
            paint.style = saveStyle
            paint.strokeWidth = saveStroke
            paint.alpha = saveAlpha
        }
    }

    private fun thick(kind: Char, light: Float) = when (kind) { '1' -> light; '2' -> light * 2; else -> light }

    private fun drawArms(c: Canvas, arms: String, x: Float, y: Float, w: Float, h: Float, light: Float, p: Paint) {
        // Pixel-aligned centre, so neighbouring cells meet exactly.
        val cx = (x + w / 2).roundToInt().toFloat()
        val cy = (y + h / 2).roundToInt().toFloat()
        val g = max(light, (light * 1.5f).roundToInt().toFloat()) // half the distance between double lines
        val up = arms[0]; val right = arms[1]; val down = arms[2]; val left = arms[3]
        fun vLine(x0: Float, t: Float, y0: Float, y1: Float) = c.drawRect(x0 - t / 2, min(y0, y1), x0 + t / 2, max(y0, y1), p)
        fun hLine(y0: Float, t: Float, x0: Float, x1: Float) = c.drawRect(min(x0, x1), y0 - t / 2, max(x0, x1), y0 + t / 2, p)
        val vDouble = up == '3' || down == '3'
        val hDouble = left == '3' || right == '3'
        val vAny = up != '0' || down != '0'
        val hAny = left != '0' || right != '0'
        val tl = light / 2

        // Horizontal arms. A double arm is two lines; where vertical double lines cross them
        // the inner line stops at the nearer one, the outer line runs to the far one.
        fun hArm(dir: Int, kind: Char) {
            if (kind == '0') return
            val edge = if (dir > 0) x + w else x
            if (kind == '3') {
                val upperStart = when { vDouble -> if (up == '3') cx + dir * g else cx - dir * g; vAny -> cx; else -> cx - dir * tl }
                val lowerStart = when { vDouble -> if (down == '3') cx + dir * g else cx - dir * g; vAny -> cx; else -> cx - dir * tl }
                hLine(cy - g, light, upperStart, edge)
                hLine(cy + g, light, lowerStart, edge)
            } else {
                val t = thick(kind, light)
                // Reach into the centre far enough to close a corner with a vertical arm.
                val reach = if (vDouble) g + tl else if (vAny) maxOf(thick(up, light), thick(down, light)) / 2 else 0f
                hLine(cy, t, cx - dir * reach, edge)
            }
        }
        fun vArm(dir: Int, kind: Char) {
            if (kind == '0') return
            val edge = if (dir > 0) y + h else y
            if (kind == '3') {
                val leftStart = when { hDouble -> if (left == '3') cy + dir * g else cy - dir * g; hAny -> cy; else -> cy - dir * tl }
                val rightStart = when { hDouble -> if (right == '3') cy + dir * g else cy - dir * g; hAny -> cy; else -> cy - dir * tl }
                vLine(cx - g, light, leftStart, edge)
                vLine(cx + g, light, rightStart, edge)
            } else {
                val t = thick(kind, light)
                val start = when {
                    // A single line meets the nearer double line (both sides double: the inner one).
                    hDouble -> if (left == '3' && right == '3') cy + dir * g else cy - dir * g
                    hAny -> cy - dir * (maxOf(thick(left, light), thick(right, light)) / 2)
                    else -> cy
                }
                vLine(cx, t, start, edge)
            }
        }
        hArm(+1, right); hArm(-1, left)
        vArm(+1, down); vArm(-1, up)
    }

    private fun drawDashed(c: Canvas, horiz: Boolean, t: Float, n: Int, x: Float, y: Float, w: Float, h: Float, p: Paint) {
        val len = if (horiz) w else h
        val seg = len / n
        val dash = seg * 0.6f
        for (i in 0 until n) {
            val a = i * seg + (seg - dash) / 2
            if (horiz) {
                val cy = (y + h / 2).roundToInt().toFloat()
                c.drawRect(x + a, cy - t / 2, x + a + dash, cy + t / 2, p)
            } else {
                val cx = (x + w / 2).roundToInt().toFloat()
                c.drawRect(cx - t / 2, y + a, cx + t / 2, y + a + dash, p)
            }
        }
    }

    private fun drawArc(c: Canvas, cp: Int, x: Float, y: Float, w: Float, h: Float, light: Float, p: Paint) {
        val cx = (x + w / 2).roundToInt().toFloat()
        val cy = (y + h / 2).roundToInt().toFloat()
        val r = minOf(w, h) / 2
        p.style = Paint.Style.STROKE
        p.strokeWidth = light
        p.isAntiAlias = true
        path.reset()
        when (cp) {
            0x256D -> { path.moveTo(cx, y + h); path.lineTo(cx, cy + r); path.quadTo(cx, cy, cx + r, cy); path.lineTo(x + w, cy) } // ╭
            0x256E -> { path.moveTo(cx, y + h); path.lineTo(cx, cy + r); path.quadTo(cx, cy, cx - r, cy); path.lineTo(x, cy) } // ╮
            0x256F -> { path.moveTo(cx, y); path.lineTo(cx, cy - r); path.quadTo(cx, cy, cx - r, cy); path.lineTo(x, cy) } // ╯
            else -> { path.moveTo(cx, y); path.lineTo(cx, cy - r); path.quadTo(cx, cy, cx + r, cy); path.lineTo(x + w, cy) } // ╰
        }
        c.drawPath(path, p)
    }

    private fun drawBlock(c: Canvas, cp: Int, x: Float, y: Float, w: Float, h: Float, p: Paint) {
        fun r(l: Float, t: Float, rr: Float, b: Float) = c.drawRect(x + w * l, y + h * t, x + w * rr, y + h * b, p)
        when (cp) {
            0x2580 -> r(0f, 0f, 1f, 0.5f)
            in 0x2581..0x2588 -> r(0f, 1f - (cp - 0x2580) / 8f, 1f, 1f)
            in 0x2589..0x258F -> r(0f, 0f, (0x2590 - cp) / 8f, 1f)
            0x2590 -> r(0.5f, 0f, 1f, 1f)
            0x2591, 0x2592, 0x2593 -> {
                val a = p.alpha
                p.alpha = (a * (cp - 0x2590) / 4f).roundToInt()
                r(0f, 0f, 1f, 1f)
                p.alpha = a
            }
            0x2594 -> r(0f, 0f, 1f, 1 / 8f)
            0x2595 -> r(7 / 8f, 0f, 1f, 1f)
            else -> {
                // Quadrants: bits UL, UR, LL, LR
                val q = when (cp) {
                    0x2596 -> 0b0010; 0x2597 -> 0b0001; 0x2598 -> 0b1000; 0x2599 -> 0b1011
                    0x259A -> 0b1001; 0x259B -> 0b1110; 0x259C -> 0b1101; 0x259D -> 0b0100
                    0x259E -> 0b0110; else -> 0b0111
                }
                if (q and 0b1000 != 0) r(0f, 0f, 0.5f, 0.5f)
                if (q and 0b0100 != 0) r(0.5f, 0f, 1f, 0.5f)
                if (q and 0b0010 != 0) r(0f, 0.5f, 0.5f, 1f)
                if (q and 0b0001 != 0) r(0.5f, 0.5f, 1f, 1f)
            }
        }
    }

    private fun drawPowerline(c: Canvas, cp: Int, x: Float, y: Float, w: Float, h: Float, light: Float, p: Paint) {
        path.reset()
        p.isAntiAlias = true
        when (cp) {
            0xE0B0 -> { path.moveTo(x, y); path.lineTo(x + w, y + h / 2); path.lineTo(x, y + h); path.close(); c.drawPath(path, p) }
            0xE0B2 -> { path.moveTo(x + w, y); path.lineTo(x, y + h / 2); path.lineTo(x + w, y + h); path.close(); c.drawPath(path, p) }
            0xE0B1, 0xE0B3 -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = light
                if (cp == 0xE0B1) { path.moveTo(x, y); path.lineTo(x + w, y + h / 2); path.lineTo(x, y + h) }
                else { path.moveTo(x + w, y); path.lineTo(x, y + h / 2); path.lineTo(x + w, y + h) }
                c.drawPath(path, p)
            }
        }
        rect.setEmpty()
    }
}
