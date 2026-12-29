package it.ortix.note

import it.ortix.note.core.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class MergeTest {
    private fun two(a: String, b: String): String? { val m = Merge.two(a, b); assertEquals("simmetrica", m, Merge.two(b, a)); return m }
    private fun three(o: String, a: String, b: String): String? { val m = Merge.three(o, a, b); assertEquals("simmetrica", m, Merge.three(o, b, a)); return m }

    @Test fun shoppingListsUnite() {
        assertEquals("- [ ] latte\n- [x] pane\n- [ ] uova\n", two("- [ ] latte\n- [ ] pane\n- [ ] uova\n", "- [ ] latte\n- [x] pane\n"))
        val m = two("- [ ] latte\n- [ ] burro\n", "- [ ] latte\n- [ ] mele\n")!!
        assertEquals(setOf("latte", "burro", "mele"), MdDoc.parse(m).tasks.map { it.body }.toSet())
        assertEquals(3, MdDoc.parse(m).tasks.size)
    }

    @Test fun withABaseRemovalsAndUnchecksStay() {
        assertEquals("- [ ] a\n- [ ] c\n- [ ] d\n", three("- [ ] a\n- [ ] b\n- [ ] c\n", "- [ ] a\n- [ ] c\n", "- [ ] a\n- [ ] b\n- [ ] c\n- [ ] d\n"))
        assertEquals("- [ ] a\n- [ ] b\n", three("- [x] a\n- [ ] b\n", "- [ ] a\n- [ ] b\n", "- [x] a\n- [ ] b\n"))
    }

    @Test fun proseInDifferentPlaces() {
        assertEquals("A\nb\nc\nd\nE\n", three("a\nb\nc\nd\ne\n", "A\nb\nc\nd\ne\n", "a\nb\nc\nd\nE\n"))
        assertNull(three("a\nb\nc\n", "a\nX\nc\n", "a\nY\nc\n"))
        assertNull(two("a\nX\nc\n", "a\nY\nc\n"))
        assertEquals("a\nb\nc\n", two("a\nc\n", "a\nb\nc\n"))
    }

    @Test fun bothKeepsEverything() {
        val m = Merge.both("a\nX\nc\n", "a\nY\nc\n")
        for (l in listOf("a", "X", "Y", "c")) assertTrue(l in m.lines())
        assertEquals(m, Merge.both("a\nY\nc\n", "a\nX\nc\n"))
    }

    @Test fun frontmatter() {
        val a = "---\ntags:\n  - casa\nmodified: 2025-01-01T10:00:00\nmio: 1\n---\n- [ ] x\n"
        val b = "---\ntags:\n  - spesa\nmodified: 2025-01-02T10:00:00\naltro: 2\n---\n- [ ] x\n"
        val d = MdDoc.parse(two(a, b)!!)
        assertEquals(setOf("casa", "spesa"), d.tags.toSet())
        assertEquals("2025-01-02T10:00:00", d.scalar("modified")); assertEquals("1", d.scalar("mio")); assertEquals("2", d.scalar("altro"))
        // Un campo che non conosciamo, con due valori: decide l'utente.
        assertNull(two("---\nmio: 1\n---\nx", "---\nmio: 2\n---\nx"))
    }

    /** Senza antenato nessuna riga di testo può sparire, qualunque cosa contengano le due copie. */
    @Test fun nothingIsEverLost() {
        val rnd = Random(11)
        val words = listOf("latte", "pane", "uova", "- [ ] latte", "- [x] latte", "- [ ] pane", "", "testo", "- [ ] uova", "🛒")
        fun some() = (0..rnd.nextInt(7)).joinToString("\n") { words[rnd.nextInt(words.size)] } + if (rnd.nextBoolean()) "\n" else ""
        fun lines(s: String) = s.lines().filter { it.isNotEmpty() }.map { it.replace("[x]", "[ ]") }.groupingBy { it }.eachCount()
        repeat(20_000) {
            val a = some(); val b = some()
            for (m in listOfNotNull(two(a, b), Merge.both(a, b))) {
                val got = lines(m)
                for (side in listOf(a, b)) for ((l, n) in lines(side)) assertTrue("«$l» persa\n--a\n$a\n--b\n$b\n--m\n$m", (got[l] ?: 0) >= n)
            }
        }
    }

    /** Con un antenato: ogni riga aggiunta da una delle due parti c'è ancora. */
    @Test fun additionsSurviveThreeWay() {
        val rnd = Random(5)
        repeat(10_000) { n ->
            val base = (0 until rnd.nextInt(8)).map { "riga$it" }
            fun change(tag: String) = base.toMutableList().apply { repeat(rnd.nextInt(3)) { if (isNotEmpty() && rnd.nextBoolean()) removeAt(rnd.nextInt(size)) else add(rnd.nextInt(size + 1), "$tag$n-$it") } }
            val a = change("a"); val b = change("b")
            val m = three(base.joinToString("\n"), a.joinToString("\n"), b.joinToString("\n"))?.lines() ?: return@repeat
            for (l in (a + b) - base.toSet()) assertTrue("$l persa: $base | $a | $b -> $m", l in m)
            for (l in base) if (l in a && l in b) assertTrue("$l persa", l in m)
        }
    }
}
