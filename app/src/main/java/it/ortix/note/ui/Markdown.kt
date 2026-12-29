package it.ortix.note.ui

import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan
import android.widget.EditText
import com.omgodse.notally.activities.TakeNote
import it.ortix.note.core.MdDoc

/** Lo stile si calcola dal testo e non si salva: nel file c'è solo ciò che si legge. */
object Markdown {
    private interface Ours
    private class Style(style: Int) : StyleSpan(style), Ours
    private class Strike : StrikethroughSpan(), Ours
    private class Mono : TypefaceSpan("monospace"), Ours
    private class Big : RelativeSizeSpan(1.2f), Ours
    private class Dim(color: Int) : ForegroundColorSpan(color), Ours
    private class Link(url: String) : URLSpan(url), Ours

    /** Un tratto con stile: [start, end) il contenuto, più ciò che lo racchiude. */
    private class Bit(val open: IntRange, val body: IntRange, val close: IntRange, val span: () -> Any)

    private val HEAD = Regex("""^#{1,6}\s+""")
    private val CODE = Regex("""`([^`\n]+)`""")
    private val BOLD = Regex("""(\*\*|__)(?=\S)(.+?)(?<=\S)\1""")
    private val ITALIC = Regex("""(?<![*\w])([*_])(?=[^\s*_])([^*_\n]*?[^\s*_])\1(?![*\w])""")
    private val STRIKE = Regex("""(~~)(?=\S)(.+?)(?<=\S)~~""")
    private val LINK = Regex("""(?<!!)\[([^\]\n]+)]\(([^)\s]+)\)""")
    private val URL = Regex("""\bhttps?://[^\s<>)\]]+""")

    private fun bits(line: String): List<Bit> {
        val out = ArrayList<Bit>()
        HEAD.find(line)?.let { m -> val r = m.range.last + 1 until line.length; out += Bit(m.range, r, IntRange.EMPTY) { Style(Typeface.BOLD) }; out += Bit(IntRange.EMPTY, r, IntRange.EMPTY) { Big() } }
        val taken = ArrayList<IntRange>()
        fun free(r: IntRange) = taken.none { r.first <= it.last && it.first <= r.last }
        for (m in CODE.findAll(line)) { taken += m.range; out += wrap(m.range, 1) { Mono() } }
        for (m in LINK.findAll(line)) if (free(m.range)) {
            taken += m.range
            val label = m.groups[1]!!.range
            out += Bit(m.range.first until label.first, label, label.last + 1..m.range.last) { Link(TakeNote.getURLFrom(m.groupValues[2])) }
        }
        for (m in URL.findAll(line)) if (free(m.range)) { taken += m.range; out += Bit(IntRange.EMPTY, m.range, IntRange.EMPTY) { Link(m.value) } }
        for (m in BOLD.findAll(line)) if (free(m.range.first..m.range.first + 1) && free(m.range.last - 1..m.range.last)) out += wrap(m.range, 2) { Style(Typeface.BOLD) }
        for (m in ITALIC.findAll(line)) if (free(m.range.first..m.range.first) && free(m.range.last..m.range.last)) out += wrap(m.range, 1) { Style(Typeface.ITALIC) }
        for (m in STRIKE.findAll(line)) if (free(m.range.first..m.range.first + 1)) out += wrap(m.range, 2) { Strike() }
        return out
    }

    private fun wrap(r: IntRange, n: Int, span: () -> Any) = Bit(r.first until r.first + n, r.first + n..r.last - n, r.last - n + 1..r.last, span)

    /** Dà stile alle righe toccate da [from, to]. */
    fun style(text: Editable, from: Int, to: Int, dim: Int) {
        var start = text.lastIndexOf('\n', (from - 1).coerceAtLeast(-1)) + 1
        if (from == 0) start = 0
        val end = text.indexOf('\n', to.coerceAtMost(text.length)).let { if (it < 0) text.length else it }
        text.getSpans(start, end, Ours::class.java).forEach(text::removeSpan)
        var at = start
        for (line in text.substring(start, end).split('\n')) {
            if (line.length <= MAX_LINE) for (b in bits(line)) {
                if (!b.body.isEmpty()) text.setSpan(b.span(), at + b.body.first, at + b.body.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                for (r in listOf(b.open, b.close)) if (!r.isEmpty()) text.setSpan(Dim(dim), at + r.first, at + r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            at += line.length + 1
        }
    }

    /** Il testo con lo stile e senza i segni: per schede, condivisione in HTML e PDF. */
    fun plain(raw: String): SpannableStringBuilder {
        val out = SpannableStringBuilder()
        raw.split('\n').forEachIndexed { n, full ->
            if (n > 0) out.append('\n')
            val task = MdDoc.TASK.matchEntire(full)
            val line = if (task == null) full else task.groupValues[1] + (if (task.groupValues[4] in "xX") "☑ " else "☐ ") + task.groupValues[5]
            val at = out.length
            out.append(line)
            if (line.length > MAX_LINE) return@forEachIndexed
            val bits = bits(line)
            for (b in bits) if (!b.body.isEmpty()) out.setSpan(b.span(), at + b.body.first, at + b.body.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            bits.flatMap { listOf(it.open, it.close) }.filter { !it.isEmpty() }.sortedByDescending { it.first }.forEach { out.delete(at + it.first, at + it.last + 1) }
        }
        return out
    }

    /** Tiene lo stile aggiornato mentre si scrive, solo dove il testo cambia. */
    fun attach(view: EditText) {
        val dim = view.currentHintTextColor.let { if (it == 0) Color.GRAY else it }
        view.text?.let { style(it, 0, it.length.coerceAtMost(MAX_FIRST), dim) }
        view.addTextChangedListener(object : TextWatcher {
            private var from = 0
            private var to = 0
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) { from = start; to = start + count }
            override fun afterTextChanged(s: Editable) = style(s, from.coerceAtMost(s.length), to.coerceAtMost(s.length), dim)
        })
    }

    /** Racchiude la selezione tra [mark], o toglie i segni se ci sono già. */
    fun toggle(text: Editable, from: Int, to: Int, mark: String) {
        val n = mark.length
        when {
            from >= n && text.length >= to + n && text.substring(from - n, from) == mark && text.substring(to, to + n) == mark -> { text.delete(to, to + n); text.delete(from - n, from) }
            to - from >= 2 * n && text.substring(from, from + n) == mark && text.substring(to - n, to) == mark -> { text.delete(to - n, to); text.delete(from, from + n) }
            else -> { text.insert(to, mark); text.insert(from, mark) }
        }
    }

    private const val MAX_LINE = 2_000
    private const val MAX_FIRST = 100_000
}
