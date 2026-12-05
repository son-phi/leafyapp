package com.example.leafyapp.ui.assistant

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.BulletSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan

/**
 * Bộ hiển thị Markdown tối giản cho câu trả lời của LLM: tiêu đề, gạch đầu dòng (2 cấp),
 * danh sách số, **đậm**, *nghiêng*, `mã`. Đủ cho văn bản trợ lý mà không cần thêm thư viện.
 */
object ChatMarkdown {

    private val inline = Regex("""\*\*(.+?)\*\*|__(.+?)__|`([^`]+)`|(?<![*\w])\*(?!\s)(.+?)(?<!\s)\*(?![*\w])""")
    private val bullet = Regex("""^(\s*)[-*•]\s+(.*)$""")
    private val numbered = Regex("""^(\s*)(\d+)[.)]\s+(.*)$""")
    private val heading = Regex("""^#{1,6}\s+(.*)$""")

    fun render(src: String, accent: Int, density: Float): CharSequence {
        val out = SpannableStringBuilder()
        val lines = src.replace("\r\n", "\n").trim().lines()
        val indentPx = (14 * density).toInt()
        val gapPx = (8 * density).toInt()

        lines.forEachIndexed { i, raw ->
            val start = out.length
            val h = heading.find(raw)
            val b = bullet.find(raw)
            val n = numbered.find(raw)
            when {
                h != null -> {
                    appendInline(out, h.groupValues[1], accent)
                    out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(RelativeSizeSpan(1.08f), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                b != null -> {
                    val level = if (b.groupValues[1].length >= 2) 1 else 0
                    appendInline(out, b.groupValues[2], accent)
                    if (level > 0) out.setSpan(LeadingMarginSpan.Standard(indentPx), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(BulletSpan(gapPx, accent), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                n != null -> {
                    out.append("${n.groupValues[2]}. ")
                    out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(ForegroundColorSpan(accent), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    appendInline(out, n.groupValues[3], accent)
                    if (n.groupValues[1].length >= 2) {
                        out.setSpan(LeadingMarginSpan.Standard(indentPx), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                else -> appendInline(out, raw.trim(), accent)
            }
            if (i < lines.lastIndex) out.append('\n')
        }
        return out
    }

    private fun appendInline(out: SpannableStringBuilder, text: String, accent: Int) {
        var last = 0
        for (m in inline.findAll(text)) {
            out.append(text, last, m.range.first)
            val s = out.length
            when {
                m.groups[1] != null || m.groups[2] != null -> {
                    out.append(m.groups[1]?.value ?: m.groups[2]!!.value)
                    out.setSpan(StyleSpan(Typeface.BOLD), s, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                m.groups[3] != null -> {
                    out.append(m.groups[3]!!.value)
                    out.setSpan(android.text.style.TypefaceSpan("monospace"), s, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(BackgroundColorSpan(0x1A1B7F4B), s, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                else -> {
                    out.append(m.groups[4]!!.value)
                    out.setSpan(StyleSpan(Typeface.ITALIC), s, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            last = m.range.last + 1
        }
        out.append(text, last, text.length)
    }
}
