package it.ortix.note.core

/**
 * Unione di due versioni di una nota. Il risultato non dipende dall'ordine degli argomenti, così due telefoni che uniscono
 * le stesse copie scrivono lo stesso file. Null: caso dubbio, si tengono entrambe e decide l'utente.
 */
object Merge {
    /** Con [base], la versione da cui sono partite tutte e due: una riga tolta da una parte sola resta tolta. */
    fun three(base: String, a: String, b: String): String? = when {
        a == b || b == base -> a
        a == base -> b
        else -> merge(base, a, b, false)
    }

    /** Senza antenato: una riga presente da una parte sola si tiene sempre. */
    fun two(a: String, b: String): String? = if (a == b) a else merge(null, a, b, false)

    /** Tutto il testo di entrambe in una nota sola, anche dove si contraddicono: lo sceglie l'utente. */
    fun both(a: String, b: String): String = if (a == b) a else merge(null, a, b, true)!!

    private fun merge(base: String?, a: String, b: String, all: Boolean): String? {
        val x = MdDoc.parse(minOf(a, b))
        val y = MdDoc.parse(maxOf(a, b))
        val o = base?.let { MdDoc.parse(it) }
        val head = head(o, x, y, all) ?: return null
        val list = (x.isList || x.text.isEmpty()) && (y.isList || y.text.isEmpty())
        val body = body(o?.bodyLines, x.bodyLines, y.bodyLines, list, all) ?: return null
        return MdDoc.build(minOf(x.bomText, y.bomText), head, body).raw
    }

    // --- frontmatter ---

    private fun head(o: MdDoc?, x: MdDoc, y: MdDoc, all: Boolean): List<String>? {
        if (x.headLines == y.headLines) return x.headLines
        if (o != null && x.headLines == o.headLines) return y.headLines
        if (o != null && y.headLines == o.headLines) return x.headLines
        if (!x.hasHead) return y.headLines
        if (!y.hasHead) return x.headLines
        // Commenti diversi: si parte dalla versione che li ha tutti.
        val (p, q) = when {
            x.trivia == y.trivia || x.trivia.containsAll(y.trivia) -> x to y
            y.trivia.containsAll(x.trivia) -> y to x
            all -> x to y
            else -> return null
        }
        var doc = MdDoc.build("", p.headLines, emptyList())
        val keys = LinkedHashMap<String, Unit>()
        for (k in p.props + q.props) keys[k.key.lowercase()] = Unit
        for (k in keys.keys) {
            val vp = value(p, k)
            val vq = value(q, k)
            if (vp == vq) continue
            val vo = o?.let { value(it, k) }
            val v = when {
                o != null && vp == vo -> vq
                o != null && vq == vo -> vp
                vp == null -> vq
                vq == null -> vp
                else -> choose(k, o, p, q, vp, vq) ?: if (all) vp else return null
            }
            if (v != vp) doc = doc.with(k, v)
        }
        return doc.headLines
    }

    private fun value(d: MdDoc, key: String) = d.props.firstOrNull { it.key.equals(key, true) }?.let { p -> d.rawProp(p).map(Lines::content) }

    private fun choose(key: String, o: MdDoc?, p: MdDoc, q: MdDoc, vp: List<String>, vq: List<String>): List<String>? = when (key) {
        "tags", "tag" -> {
            val gone = o?.tags.orEmpty().filter { it !in p.tags || it !in q.tags }
            val merged = (p.tags + q.tags).distinct() - gone.toSet()
            MdDoc.build("", p.headLines, emptyList()).withTags(merged).let { value(it, key) } ?: vp
        }
        "modified" -> pick(p, q, key, vp, vq) { m, n -> m >= n }
        "created" -> pick(p, q, key, vp, vq) { m, n -> m <= n }
        "pinned" -> if (p.pinned) vp else vq
        "archived" -> if (p.archived) vq else vp
        "type" -> vp
        "color" -> if ((p.date("modified") ?: 0) >= (q.date("modified") ?: 0)) vp else vq
        else -> null
    }

    private fun pick(p: MdDoc, q: MdDoc, key: String, vp: List<String>, vq: List<String>, first: (Long, Long) -> Boolean): List<String>? {
        val m = p.date(key) ?: return null
        val n = q.date(key) ?: return null
        return if (first(m, n)) vp else vq
    }

    // --- corpo ---

    private fun body(o: List<String>?, x: List<String>, y: List<String>, list: Boolean, all: Boolean): List<String>? {
        val a = x.map(Lines::content)
        val b = y.map(Lines::content)
        val out = ArrayList<String>()
        if (o == null) {
            val same = Diff.matches(a, b) ?: if (all) emptyList() else return null
            var i = 0
            var j = 0
            for ((m, n) in same + (a.size to b.size)) {
                out += gap(null, a.subList(i, m), b.subList(j, n), list, all) ?: return null
                if (m < a.size) out += a[m]
                i = m + 1; j = n + 1
            }
        } else {
            val c = o.map(Lines::content)
            val ca = Diff.matches(c, a)?.toMap() ?: return null
            val cb = Diff.matches(c, b)?.toMap() ?: return null
            var i = 0
            var j = 0
            var k = 0
            for (n in 0..c.size) {
                val m = if (n == c.size) a.size else ca[n] ?: continue
                val l = if (n == c.size) b.size else cb[n] ?: continue
                out += gap(c.subList(k, n), a.subList(i, m), b.subList(j, l), list, all) ?: return null
                if (n < c.size) out += c[n]
                i = m + 1; j = l + 1; k = n + 1
            }
        }
        val eols = (x + y).map(Lines::eol).filter { it.isNotEmpty() }.distinct()
        val eol = if (eols.size == 1) eols[0] else if (eols.isEmpty()) "\n" else eols.min()
        val end = (x.lastOrNull()?.endsWith("\n") ?: true) || (y.lastOrNull()?.endsWith("\n") ?: true)
        // Con un solo tipo di fine riga il risultato è esatto; se sono mescolati ogni riga nota tiene il suo.
        val known = if (eols.size > 1) (y + x).filter { it.endsWith("\n") }.associate { Lines.content(it) to Lines.eol(it) } else emptyMap()
        return out.mapIndexed { n, l -> if (n == out.lastIndex && !end) l else l + (known[l] ?: eol) }
    }

    /** Un tratto diverso tra due righe uguali. */
    private fun gap(o: List<String>?, a: List<String>, b: List<String>, list: Boolean, all: Boolean): List<String>? {
        if (a == b) return a
        if (o != null && a == o) return b
        if (o != null && b == o) return a
        if (list) return items(o, a, b)
        if (a.isEmpty()) return b
        if (b.isEmpty()) return a
        states(o, a, b)?.let { return it }
        // Tutti e due hanno aggiunto qualcosa nello stesso punto: si tiene tutto, uno dopo l'altro.
        if (all || (o != null && o.isEmpty())) return a + b
        return null
    }

    private fun parts(l: String) = MdDoc.TASK.matchEntire(l)
    private fun key(l: String) = parts(l)?.groupValues?.get(5)?.trim() ?: l
    private fun checked(l: String) = parts(l)?.groupValues?.get(4)?.lowercase() == "x"

    /** Stesse righe, con caselle spuntate in modo diverso. */
    private fun states(o: List<String>?, a: List<String>, b: List<String>): List<String>? {
        if (a.size != b.size || a.indices.any { a[it] != b[it] && (parts(a[it]) == null || parts(b[it]) == null || key(a[it]) != key(b[it])) }) return null
        return a.indices.map { state(o, a[it], b[it]) }
    }

    /** Con un antenato vince chi ha cambiato; senza, vince la spunta. */
    private fun state(o: List<String>?, a: String, b: String): String {
        if (checked(a) == checked(b)) return minOf(a, b)
        val before = o?.firstOrNull { key(it) == key(a) }?.let(::checked) ?: false
        return if (checked(a) != before) a else b
    }

    /** Liste: l'ordine conta poco, quindi si uniscono le voci. */
    private fun items(o: List<String>?, a: List<String>, b: List<String>): List<String> {
        val out = ArrayList<String>()
        // Voci uguali ripetute si abbinano una a una.
        val left = b.toMutableList()
        val base = o.orEmpty().toMutableList()
        for (l in a) {
            val j = left.indexOfFirst { key(it) == key(l) }
            val k = base.indexOfFirst { key(it) == key(l) }
            if (j >= 0) out += state(o, l, left.removeAt(j)) else if (k < 0) out += l
            if (k >= 0) base.removeAt(k)
        }
        for (l in left) {
            val k = base.indexOfFirst { key(it) == key(l) }
            if (k < 0) out += l else base.removeAt(k)
        }
        return out
    }
}
