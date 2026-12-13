package com.rauf.gloryv2

import android.graphics.Color
import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.SpannedString
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan

object AnsiRenderer {

    private val ANSI_PATTERN = Regex("\u001B\\[([0-9;]*)m")
    private const val MAX_CACHE_LINES = 350

    private val lineCache = object : LinkedHashMap<String, SpannedString>(400, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SpannedString>?): Boolean {
            return size > MAX_CACHE_LINES
        }
    }

    private val STD_COLORS = intArrayOf(
        Color.rgb(30, 41, 59),     // 30 black
        Color.rgb(239, 68, 68),    // 31 red
        Color.rgb(34, 197, 94),    // 32 green
        Color.rgb(234, 179, 8),    // 33 yellow
        Color.rgb(59, 130, 246),   // 34 blue
        Color.rgb(192, 132, 252),  // 35 magenta
        Color.rgb(34, 211, 238),   // 36 cyan
        Color.rgb(226, 232, 240)   // 37 white
    )

    private val BRIGHT_COLORS = intArrayOf(
        Color.rgb(100, 116, 139),  // 90 bright black
        Color.rgb(248, 113, 113),  // 91 bright red
        Color.rgb(74, 222, 128),   // 92 bright green
        Color.rgb(250, 204, 21),   // 93 bright yellow
        Color.rgb(96, 165, 250),   // 94 bright blue
        Color.rgb(232, 121, 249),  // 95 bright magenta
        Color.rgb(103, 232, 249),  // 96 bright cyan
        Color.rgb(248, 250, 252)   // 97 bright white
    )

    private fun color256(idx: Int): Int {
        if (idx in 0..7) return STD_COLORS[idx]
        if (idx in 8..15) return BRIGHT_COLORS[idx - 8]
        if (idx in 16..231) {
            val c = idx - 16
            val r = (c / 36) % 6
            val g = (c / 6) % 6
            val b = c % 6
            fun lvl(v: Int) = if (v == 0) 0 else v * 40 + 55
            return Color.rgb(lvl(r), lvl(g), lvl(b))
        }
        if (idx in 232..255) {
            val v = 8 + (idx - 232) * 10
            return Color.rgb(v, v, v)
        }
        return Color.rgb(226, 232, 240)
    }

    fun stripAnsi(input: String): String {
        return if (!input.contains('\u001B')) input else ANSI_PATTERN.replace(input, "")
    }

    fun renderLines(lines: List<String>): CharSequence {
        if (lines.isEmpty()) return ""
        val out = SpannableStringBuilder()
        val lastIdx = lines.size - 1
        for (i in 0 until lines.size) {
            out.append(renderLineCached(lines[i]))
            if (i < lastIdx) out.append('\n')
        }
        return out
    }

    private fun renderLineCached(line: String): CharSequence {
        if (line.isEmpty() || !line.contains('\u001B')) return line
        synchronized(lineCache) {
            lineCache[line]?.let { return it }
        }
        val rendered = SpannedString.valueOf(render(line))
        synchronized(lineCache) {
            lineCache[line] = rendered
        }
        return rendered
    }

    fun render(input: String): SpannableStringBuilder {
        val out = SpannableStringBuilder()
        if (!input.contains('\u001B')) {
            out.append(input)
            return out
        }
        var fg: Int? = null
        var bg: Int? = null
        var bold = false

        var lastIdx = 0
        for (match in ANSI_PATTERN.findAll(input)) {
            if (match.range.first > lastIdx) {
                appendStyled(out, input.substring(lastIdx, match.range.first), fg, bg, bold)
            }
            lastIdx = match.range.last + 1

            val codeStr = match.groupValues[1]
            if (codeStr.isEmpty()) {
                fg = null; bg = null; bold = false
                continue
            }
            val codes = codeStr.split(";").mapNotNull { it.toIntOrNull() }
            var i = 0
            while (i < codes.size) {
                when (val code = codes[i]) {
                    0 -> { fg = null; bg = null; bold = false }
                    1 -> bold = true
                    22 -> bold = false
                    in 30..37 -> fg = STD_COLORS[code - 30]
                    39 -> fg = null
                    in 40..47 -> bg = STD_COLORS[code - 40]
                    49 -> bg = null
                    in 90..97 -> fg = BRIGHT_COLORS[code - 90]
                    in 100..107 -> bg = BRIGHT_COLORS[code - 100]
                    38 -> {
                        if (i + 2 < codes.size && codes[i + 1] == 5) {
                            fg = color256(codes[i + 2]); i += 2
                        } else if (i + 4 < codes.size && codes[i + 1] == 2) {
                            fg = Color.rgb(
                                codes[i + 2].coerceIn(0, 255),
                                codes[i + 3].coerceIn(0, 255),
                                codes[i + 4].coerceIn(0, 255)
                            )
                            i += 4
                        }
                    }
                    48 -> {
                        if (i + 2 < codes.size && codes[i + 1] == 5) {
                            bg = color256(codes[i + 2]); i += 2
                        } else if (i + 4 < codes.size && codes[i + 1] == 2) {
                            bg = Color.rgb(
                                codes[i + 2].coerceIn(0, 255),
                                codes[i + 3].coerceIn(0, 255),
                                codes[i + 4].coerceIn(0, 255)
                            )
                            i += 4
                        }
                    }
                }
                i++
            }
        }
        if (lastIdx < input.length) {
            appendStyled(out, input.substring(lastIdx), fg, bg, bold)
        }
        return out
    }

    private fun appendStyled(
        out: SpannableStringBuilder,
        text: String,
        fg: Int?,
        bg: Int?,
        bold: Boolean
    ) {
        if (text.isEmpty()) return
        val start = out.length
        out.append(text)
        val end = out.length
        if (fg != null) {
            out.setSpan(ForegroundColorSpan(fg), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (bg != null) {
            out.setSpan(BackgroundColorSpan(bg), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (bold) {
            out.setSpan(StyleSpan(Typeface.BOLD), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}
