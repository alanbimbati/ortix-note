package it.ortix.note.core

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Una casella di una lista. [src] è la riga di partenza nel testo, -1 se è nuova. */
data class Task(val body: String, val checked: Boolean, val src: Int = -1)

/** Ciò che l'utente ha cambiato: null vuol dire «non toccato». */
class Edit(
    val title: String? = null,
    val text: String? = null,
    val tasks: List<Task>? = null,
    val tags: List<String>? = null,
    val color: String? = null,
    val pinned: Boolean? = null,
    val archived: Boolean? = null,
)

/** Righe con il loro fine riga, così il file si ricompone identico. */
internal object Lines {
    fun split(raw: String): List<String> {
        val out = ArrayList<String>()
        var from = 0
        while (from < raw.length) {
            val nl = raw.indexOf('\n', from)
            val to = if (nl < 0) raw.length else nl + 1
            out += raw.substring(from, to)
            from = to
        }
        return out
    }

    fun content(line: String) = line.removeSuffix("\n").let { if (line.endsWith("\r\n")) it.removeSuffix("\r") else it }
    fun eol(line: String) = line.substring(content(line).length)
}

/**
 * Un file Markdown, conservato riga per riga. Ogni modifica tocca solo le righe interessate: campi, commenti e testo
 * che l'app non conosce restano identici.
 */
class MdDoc private constructor(private val bom: String, private val head: List<String>, private val body: List<String>) {

    /** Un campo del frontmatter: righe [from, to) di [head]. */
    class Prop(val key: String, val from: Int, val to: Int)

    val raw: String = buildString { append(bom); head.forEach(::append); body.forEach(::append) }
    private val eol: String = (head + body).firstOrNull { it.endsWith("\n") }?.let(Lines::eol) ?: "\n"

    val hasHead get() = head.isNotEmpty()
    val props: List<Prop> = propsOf(head)

    // Le righe vuote in cima e in fondo si conservano ma non si mostrano.
    private val first: Int
    private val last: Int
    init {
        val full = body.indices.filter { Lines.content(body[it]).isNotEmpty() }
        first = if (full.isEmpty()) body.size else full.first()
        last = if (full.isEmpty()) body.size else full.last() + 1
    }
    private val shown get() = body.subList(first, last)

    val text: String = shown.joinToString("\n", transform = Lines::content)

    // --- corpo ---

    fun withText(new: String): MdDoc {
        if (new == text) return this
        val old = shown
        val lines = new.split("\n")
        val match = HashMap<Int, Int>()
        Diff.matches(old.map(Lines::content), lines)?.forEach { (o, n) -> match[n] = o }
        val end = old.lastOrNull()?.let(Lines::eol) ?: eol
        val out = lines.mapIndexed { i, l ->
            if (i == lines.lastIndex) l + end else l + (match[i]?.let { Lines.eol(old[it]) }?.ifEmpty { null } ?: eol)
        }
        return MdDoc(bom, head, body.subList(0, first) + (if (new.isEmpty()) emptyList() else out) + body.subList(last, body.size))
    }

    val isList: Boolean = if (text.isEmpty()) scalar("type").equals("list", true)
    else raw.length <= MAX_LIST && shown.all { val c = Lines.content(it); c.isEmpty() || TASK.matches(c) }

    val tasks: List<Task> = if (!isList) emptyList() else shown.mapIndexedNotNull { i, l ->
        TASK.matchEntire(Lines.content(l))?.let { Task(it.groupValues[5].trim(), it.groupValues[4] in CHECKED, i) }
    }

    fun withTasks(new: List<Task>): MdDoc {
        if (!isList && text.isNotEmpty()) return this
        val kept = new.filter { it.src >= 0 || it.body.isNotBlank() }
        if (kept == tasks) return this
        val old = shown
        val style = old.firstNotNullOfOrNull { TASK.matchEntire(Lines.content(it)) }?.groupValues?.get(2)?.takeIf { it in "-*+" } ?: "-"
        val out = ArrayList<String>()
        for (t in kept) {
            val parts = t.body.split('\n').map { it.trim('\r', ' ', '\t') }.filter { it.isNotEmpty() }.ifEmpty { listOf("") }
            val box = if (t.checked) "x" else " "
            val source = old.getOrNull(t.src)
            if (source == null) parts.forEach { out += "$style [$box] $it" }
            else {
                val before = tasks.first { it.src == t.src }
                if (before == t) out += Lines.content(source)
                else {
                    val g = TASK.matchEntire(Lines.content(source))!!.groupValues
                    val state = if (before.checked == t.checked) g[4] else box
                    val rest = if (before.body == parts[0]) g[5] else g[5].takeWhile { it == ' ' || it == '\t' } + parts[0]
                    out += "${g[1]}${g[2]}${g[3]}[$state] $rest"
                    parts.drop(1).forEach { out += "${g[1]}$style [$box] $it" }
                }
                // Le righe vuote seguono la casella che le precede.
                var i = t.src + 1
                while (i < old.size && Lines.content(old[i]).isEmpty()) { out += ""; i++ }
            }
        }
        while (out.isNotEmpty() && out.last().isEmpty()) out.removeAt(out.lastIndex)
        val doc = withText(out.joinToString("\n"))
        return if (out.isEmpty()) doc.with("type", listOf("type: list")) else doc
    }

    // --- frontmatter ---

    private fun prop(key: String) = props.firstOrNull { it.key.equals(key, true) }
    fun rawProp(p: Prop) = head.subList(p.from, p.to)
    fun has(key: String) = prop(key) != null

    fun scalar(key: String): String? {
        val p = prop(key) ?: return null
        return unquote(plain(afterColon(head[p.from]))).takeIf { p.to - p.from == 1 }
    }

    fun list(key: String): List<String> {
        val p = prop(key) ?: return emptyList()
        val inline = plain(afterColon(head[p.from]))
        if (inline.startsWith("[")) {
            val all = plain((listOf(inline) + head.subList(p.from + 1, p.to).map { Lines.content(it).trim() }).joinToString(" "))
            return splitFlow(all.removePrefix("[").substringBeforeLast("]")).map(::unquote).filter { it.isNotEmpty() }
        }
        if (inline.isNotEmpty()) return unquote(inline).split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        return head.subList(p.from + 1, p.to).map { Lines.content(it).trim() }.filter { it.startsWith("- ") }
            .map { unquote(plain(it.drop(2).trim())) }.filter { it.isNotEmpty() }
    }

    /** Sostituisce, aggiunge o (con null) toglie un campo. */
    fun with(key: String, lines: List<String>?): MdDoc {
        val p = prop(key)
        val new = lines.orEmpty().map { it + eol }
        if (p == null) {
            if (lines == null) return this
            if (!hasHead) return MdDoc(bom, listOf("---$eol") + new + "---$eol", body)
            return MdDoc(bom, head.dropLast(1) + new + head.last(), body)
        }
        return MdDoc(bom, head.subList(0, p.from) + new + head.subList(p.to, head.size), body)
    }

    private fun withScalar(key: String, value: String): MdDoc {
        val p = prop(key) ?: return with(key, listOf("$key: $value"))
        val line = Lines.content(head[p.from])
        val old = afterColon(line).trim()
        val comment = old.removePrefix(plain(old)).takeIf { it.trim().startsWith("#") }?.let { if (it[0] == '#') " $it" else it }.orEmpty()
        return with(key, listOf(line.substringBefore(':') + ": " + value + comment))
    }

    val tagKey get() = if (!has("tags") && has("tag")) "tag" else "tags"
    val tags: List<String> get() = list(tagKey).map { it.removePrefix("#") }.distinct()

    fun withTags(new: List<String>): MdDoc {
        if (new == tags) return this
        val key = tagKey
        val p = prop(key)
        val name = p?.let { Lines.content(head[it.from]).substringBefore(':') } ?: key
        if (new.isEmpty()) return with(key, null)
        val flow = p != null && plain(afterColon(head[p.from])).startsWith("[")
        return with(key, if (flow) listOf("$name: [" + new.joinToString(", ", transform = ::quote) + "]") else listOf("$name:") + new.map { "  - " + quote(it) })
    }

    val color: String? get() = scalar("color")?.lowercase()?.takeIf { it in COLORS }
    val pinned: Boolean get() = truthy(scalar("pinned"))
    val archived: Boolean get() = truthy(scalar("archived"))
    fun date(key: String): Long? = scalar(key)?.let { Dates.parse(it) }

    /** Il titolo: il nome del file, oppure `title` se il nome non poteva contenerlo. */
    fun title(stem: String): String {
        val t = scalar("title") ?: return stem
        val safe = Names.sanitize(t)
        return if (stem == safe || (stem.startsWith("$safe ") && stem.drop(safe.length + 1).toIntOrNull() != null)) t else stem
    }

    /** Applica le modifiche. Il nome del file lo decide chi chiama. */
    fun edit(e: Edit, stem: String, now: Long): MdDoc {
        var d = this
        e.text?.let { d = d.withText(it) }
        e.tasks?.let { d = d.withTasks(it) }
        e.tags?.let { d = d.withTags(it) }
        e.title?.takeIf { it != title(stem) }?.let { t ->
            val ours = has("title") && scalar("title") == title(stem) && title(stem) != stem
            if (t.isNotEmpty() && Names.sanitize(t) != t) d = d.withScalar("title", quote(t))
            else if (ours) d = d.with("title", null)
        }
        val content = d !== this || (e.title != null && e.title != title(stem))
        e.color?.takeIf { it != (color ?: DEFAULT) }?.let { d = if (it == DEFAULT) d.with("color", null) else d.withScalar("color", it) }
        e.pinned?.takeIf { it != pinned }?.let { d = if (it) d.withScalar("pinned", "true") else d.with("pinned", null) }
        e.archived?.takeIf { it != archived }?.let { d = if (it) d.withScalar("archived", "true") else d.with("archived", null) }
        if (content) d.scalar("modified")?.let { old -> Dates.like(old, now)?.let { d = d.withScalar("modified", it) } }
        return d
    }

    // Per l'unione.
    internal val bomText get() = bom
    internal val headLines get() = head
    internal val bodyLines get() = body
    internal val trivia: List<String> get() {
        val used = props.flatMap { it.from until it.to }.toSet()
        return head.indices.filter { it != 0 && it != head.lastIndex && it !in used }.map { Lines.content(head[it]) }.filter { it.isNotBlank() }
    }

    companion object {
        const val DEFAULT = "default"
        const val MAX_LIST = 200_000
        val COLORS = setOf("coral", "orange", "sand", "storm", "fog", "sage", "mint", "dusk", "flower", "blossom", "clay")
        val TASK = Regex("""^(\s*)([-*+]|\d{1,9}[.)])(\s+)\[(.)](?:\s(.*))?$""")
        private val CHECKED = setOf("x", "X")
        private val COMMENT = Regex("""\s+#.*$""")
        private const val BOM = "\uFEFF"

        fun parse(raw: String): MdDoc {
            val bom = if (raw.startsWith(BOM)) BOM else ""
            val lines = Lines.split(raw.substring(bom.length))
            if (lines.isNotEmpty() && Lines.content(lines[0]).trimEnd() == "---" && lines[0].endsWith("\n")) {
                val close = (1 until lines.size).firstOrNull { Lines.content(lines[it]).trimEnd().let { c -> c == "---" || c == "..." } }
                if (close != null && isMapping(lines.subList(1, close))) return MdDoc(bom, lines.subList(0, close + 1), lines.subList(close + 1, lines.size))
            }
            return MdDoc(bom, emptyList(), lines)
        }

        internal fun build(bom: String, head: List<String>, body: List<String>) = MdDoc(bom, head, body)

        fun create(e: Edit, list: Boolean, now: Long): MdDoc {
            val stamp = Dates.format(now)
            var d = MdDoc("", listOf("---\n", "created: $stamp\n", "modified: $stamp\n", "---\n"), emptyList())
            if (list && e.tasks.orEmpty().none { it.body.isNotBlank() }) d = d.with("type", listOf("type: list"))
            return d.edit(e, "", now)
        }

        private fun keyOf(line: String): String? {
            val c = Lines.content(line)
            if (c.isEmpty() || c[0].isWhitespace() || c[0] in "#-{}[]&*!|>%@`,?") return null
            val end = Regex(":(?=\\s|$)").find(c)?.range?.first ?: return null
            return unquote(c.substring(0, end).trim()).ifEmpty { null }
        }

        /** Vero se è un elenco di campi di primo livello: altrimenti non si tocca e si mostra come testo. */
        private fun isMapping(inner: List<String>): Boolean {
            var key = false
            for (l in inner) {
                val c = Lines.content(l)
                if (c.isBlank() || c.startsWith("#")) continue
                if (keyOf(l) != null) key = true
                else if (!key || !(c[0].isWhitespace() || c.startsWith("- ") || c == "-")) return false
            }
            return true
        }

        private fun propsOf(head: List<String>): List<Prop> {
            val out = ArrayList<Prop>()
            val starts = (1 until head.lastIndex).filter { keyOf(head[it]) != null }
            starts.forEachIndexed { n, s ->
                var end = starts.getOrNull(n + 1) ?: head.lastIndex
                while (end - 1 > s && Lines.content(head[end - 1]).let { it.isBlank() || it.startsWith("#") }) end--
                out += Prop(keyOf(head[s])!!, s, end)
            }
            return out
        }

        private fun afterColon(line: String) = Regex(":(?=\\s|$)").find(Lines.content(line))?.let { Lines.content(line).substring(it.range.last + 1) } ?: ""

        /** Il valore senza commento in coda. Tra virgolette il `#` fa parte del testo. */
        private fun plain(v: String): String {
            val t = v.trim()
            if (t.startsWith("\"") || t.startsWith("'")) {
                val q = t[0]
                var i = 1
                while (i < t.length) {
                    if (q == '"' && t[i] == '\\') i++ else if (t[i] == q) { if (q == '\'' && t.getOrNull(i + 1) == '\'') i++ else return t.substring(0, i + 1) }
                    i++
                }
                return t
            }
            return if (t.startsWith("#")) "" else t.replace(COMMENT, "")
        }

        private fun unquote(v: String): String {
            if (v.length >= 2 && v[0] == '\'' && v.last() == '\'') return v.substring(1, v.length - 1).replace("''", "'")
            if (v.length < 2 || v[0] != '"' || v.last() != '"') return v
            val s = v.substring(1, v.length - 1)
            val out = StringBuilder()
            var i = 0
            while (i < s.length) {
                if (s[i] == '\\' && i + 1 < s.length) { i++; out.append(when (s[i]) { 'n' -> '\n'; 't' -> '\t'; else -> s[i] }) } else out.append(s[i])
                i++
            }
            return out.toString()
        }

        /** Tra virgolette solo se serve. */
        fun quote(v: String): String {
            val plain = v.isNotEmpty() && v == v.trim() && v[0] !in "#-{}[]&*!|>%@`,?'\":" && !v.contains(": ") && !v.endsWith(":") && !v.contains(" #") &&
                v.none { it in "[]{},\n\t" } && v.lowercase() !in setOf("true", "false", "yes", "no", "on", "off", "null", "~") && v.toDoubleOrNull() == null && !v[0].isDigit()
            return if (plain) v else "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\t", " ") + "\""
        }

        private fun splitFlow(s: String): List<String> {
            val out = ArrayList<String>()
            val cur = StringBuilder()
            var q: Char? = null
            for (ch in s) {
                if (q != null) { cur.append(ch); if (ch == q) q = null }
                else if (ch == ',') { out += cur.toString().trim(); cur.clear() }
                else { if ((ch == '"' || ch == '\'') && cur.isBlank()) q = ch; cur.append(ch) }
            }
            out += cur.toString().trim()
            return out
        }

        private fun truthy(v: String?) = v?.lowercase() in setOf("true", "yes", "on")

        /** Un'etichetta scritta a mano, resa un tag valido di Obsidian. */
        fun cleanTag(v: String) = v.trim().removePrefix("#").replace(Regex("[\\s,#\\[\\]{}\"':]+"), "-").trim('-')

        /** Il testo con la casella della riga in [offset] spuntata o no, se [offset] cade sulla casella: indice e nuovo carattere. */
        fun toggleAt(text: CharSequence, offset: Int): Pair<Int, Char>? {
            if (offset > text.length) return null
            val from = text.lastIndexOf('\n', offset - 1) + 1
            val to = text.indexOf('\n', offset).let { if (it < 0) text.length else it }
            if (from > to) return null
            val m = TASK.matchEntire(text.subSequence(from, to).toString()) ?: return null
            val box = m.groups[4]!!.range.first
            if (offset - from !in m.groups[1]!!.value.length..box + 1) return null
            return from + box to if (m.groupValues[4] in CHECKED) ' ' else 'x'
        }
    }
}

object Dates {
    private val SHAPE = Regex("""^(\d{4}-\d{2}-\d{2})(?:([T ])(\d{2}:\d{2})(:\d{2})?(\.\d+)?(Z|[+-]\d{2}:?\d{2})?)?$""")
    private val SECONDS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    fun format(ms: Long): String = local(ms).format(SECONDS)
    private fun local(ms: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault())

    fun parse(v: String): Long? = runCatching {
        val (day, sep, hm, sec, _, zone) = SHAPE.matchEntire(v.trim())!!.destructured
        if (sep.isEmpty()) return LocalDate.parse(day).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val t = "${day}T$hm${sec.ifEmpty { ":00" }}"
        if (zone.isEmpty()) LocalDateTime.parse(t).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        else OffsetDateTime.parse(t + if (zone == "Z" || ':' in zone) zone else zone.take(3) + ":" + zone.drop(3)).toInstant().toEpochMilli()
    }.getOrNull()

    /** [now] nello stesso formato di [old]; null se [old] non è una data riconosciuta: allora non si tocca. */
    fun like(old: String, now: Long): String? {
        if (parse(old) == null) return null
        val (_, sep, _, sec, _, zone) = SHAPE.matchEntire(old.trim())!!.destructured
        if (sep.isEmpty()) return local(now).toLocalDate().toString()
        if (zone.isNotEmpty()) {
            val z = if (zone == "Z") java.time.ZoneOffset.UTC else ZoneId.systemDefault().rules.getOffset(Instant.ofEpochMilli(now))
            return DateTimeFormatter.ofPattern("yyyy-MM-dd'$sep'HH:mm:ssXXX").format(Instant.ofEpochMilli(now).atOffset(z))
        }
        return local(now).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'$sep'HH:mm" + if (sec.isEmpty()) "" else ":ss"))
    }
}
