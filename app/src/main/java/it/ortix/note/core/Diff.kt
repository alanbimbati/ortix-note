package it.ortix.note.core

/** Righe uguali tra due elenchi, nello stesso ordine (Myers). */
internal object Diff {
    private const val MAX = 1500

    /** Coppie (indice in [a], indice in [b]), crescenti. Null se i due elenchi sono troppo diversi per confrontarli. */
    fun matches(a: List<String>, b: List<String>): List<Pair<Int, Int>>? {
        var p = 0
        while (p < a.size && p < b.size && a[p] == b[p]) p++
        var s = 0
        while (s < a.size - p && s < b.size - p && a[a.size - 1 - s] == b[b.size - 1 - s]) s++
        val mid = middle(a.subList(p, a.size - s), b.subList(p, b.size - s)) ?: return null
        return (0 until p).map { it to it } + mid.map { (x, y) -> x + p to y + p } + (s downTo 1).map { a.size - it to b.size - it }
    }

    private fun middle(a: List<String>, b: List<String>): List<Pair<Int, Int>>? {
        if (a.isEmpty() || b.isEmpty()) return emptyList()
        val max = minOf(a.size + b.size, MAX)
        val v = IntArray(2 * max + 3)
        val trace = ArrayList<IntArray>()
        val o = max + 1
        for (d in 0..max) {
            trace += v.copyOfRange(o - d - 1, o + d + 2)
            for (k in -d..d step 2) {
                var x = if (k == -d || (k != d && v[o + k - 1] < v[o + k + 1])) v[o + k + 1] else v[o + k - 1] + 1
                while (x < a.size && x - k < b.size && a[x] == b[x - k]) x++
                v[o + k] = x
                if (x >= a.size && x - k >= b.size) return back(a.size, b.size, d, trace)
            }
        }
        return null
    }

    private fun back(n: Int, m: Int, last: Int, trace: List<IntArray>): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var x = n
        var y = m
        for (d in last downTo 0) {
            val v = trace[d]
            val at = { k: Int -> v[k + d + 1] }
            val k = x - y
            val prev = if (k == -d || (k != d && at(k - 1) < at(k + 1))) k + 1 else k - 1
            val px = if (d == 0) 0 else at(prev)
            val py = if (d == 0) 0 else px - prev
            while (x > px && y > py) { x--; y--; out += x to y }
            x = px; y = py
        }
        return out.asReversed()
    }
}
