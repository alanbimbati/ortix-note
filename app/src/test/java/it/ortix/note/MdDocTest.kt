package it.ortix.note

import it.ortix.note.core.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class MdDocTest {
    private val now = 1_766_678_400_000L
    private fun edit(raw: String, e: Edit, stem: String = "Nota") = MdDoc.parse(raw).edit(e, stem, now).raw

    private val strange = listOf(
        "", "\n", "\n\n\n", "ciao", "ciao\n", "\r\n", "a\r\nb\nc\r\n", "---", "---\n", "---\n---", "---\n---\n", "---\ntesto\n---\n",
        "---\na: 1\n", "---\na: 1\n---", "---\na: 1\n...\ntesto", "\uFEFF---\ntags: [a]\n---\nx", "a\u2028b\u0085c", "\t- [ ] x\n", "- [ ]\n- [x]  due  \n",
        "---\n# commento\ntags: # quali\n  - uno\n  # in mezzo\n  - \"due: tre\"\naliases:\n- A\n- B\nnidi:\n  a:\n    b: |\n      riga\n\n      altra\n---\n\n\ntesto  \n\n\n",
        "---\nchiave senza due punti\n---\n", "* * *\n---\n- - -\n", "\\- [ ] no\n%% nota %%\n![[foto.png]] [[link|alias]] ^abc\n",
    )

    @Test fun roundTripIsIdentical() {
        for (s in strange) assertEquals(s, MdDoc.parse(s).raw)
        val rnd = Random(7)
        val bits = listOf("---", "\n", "\r\n", "a: 1", "tags:", "  - x", "- [ ] ", "- [x] y", "#", " ", "\"", "'", "\uFEFF", "é", "🛒", "\r", "\u0000", ":")
        repeat(20_000) {
            val s = (0..rnd.nextInt(14)).joinToString("") { bits[rnd.nextInt(bits.size)] }
            val d = MdDoc.parse(s)
            assertEquals(s, d.raw)
            // Rimettere ciò che si vede non cambia nulla.
            assertEquals(s, d.edit(Edit(text = d.text), "Nota", now).raw)
            assertEquals(s, d.edit(Edit(tasks = d.tasks.takeIf { d.isList }, tags = d.tags, color = d.color, pinned = d.pinned, archived = d.archived), "Nota", now).raw)
            // Il testo scritto si rilegge uguale.
            assertEquals("uno\ndue", d.edit(Edit(text = "uno\ndue"), "Nota", now).text)
        }
    }

    @Test fun changingTheTextKeepsTheRest() {
        val raw = "---\r\ncssclasses: [x, y] # mio\r\ntags:\r\n  - casa\r\nmodified: 2020-01-02\r\n---\r\n\r\nuno\r\ndue\r\ntre\r\n\r\n"
        val out = edit(raw, Edit(text = "uno\nDUE\ntre"))
        assertEquals(raw.replace("due", "DUE").replace("2020-01-02", Dates.format(now).take(10)), out)
    }

    @Test fun noFrontmatterIsAddedForText() = assertEquals("b\n", edit("a\n", Edit(text = "b")))

    @Test fun listTouchesOnlyTheChangedItem() {
        val raw = "* [ ] latte\n\n1. [X]   pane \n\t+ [-] forse\n"
        val d = MdDoc.parse(raw)
        assertTrue(d.isList)
        assertEquals(listOf("latte", "pane", "forse"), d.tasks.map { it.body })
        val t = d.tasks.toMutableList()
        t[0] = t[0].copy(checked = true)
        assertEquals(raw.replace("* [ ] latte", "* [x] latte"), d.withTasks(t).raw)
        t[1] = t[1].copy(body = "pane nero")
        assertEquals("* [x] latte\n\n1. [X]   pane nero\n\t+ [-] forse\n", d.withTasks(t).raw)
        assertEquals("* [ ] latte\n\n\t+ [-] forse\n* [ ] uova\n", d.withTasks(listOf(d.tasks[0], d.tasks[2], Task("uova", false))).raw)
    }

    @Test fun emptiedListIsStillAList() {
        val d = MdDoc.parse("- [ ] a\n")
        val e = d.withTasks(emptyList())
        assertTrue(e.isList); assertEquals("", e.text)
    }

    @Test fun textAroundTasksMakesItANote() {
        assertFalse(MdDoc.parse("Spesa:\n- [ ] latte\n").isList)
        assertFalse(MdDoc.parse("").isList)
        assertTrue(MdDoc.parse("---\ntype: list\n---\n").isList)
    }

    @Test fun tagsInEveryShape() {
        assertEquals(listOf("a", "b c", "d"), MdDoc.parse("---\ntags: [a, \"b c\", '#d']\n---\n").tags)
        assertEquals(listOf("a", "b"), MdDoc.parse("---\ntags: a, b\n---\n").tags)
        assertEquals(listOf("a", "b"), MdDoc.parse("---\nTags:\n- a\n- \"b\" # x\n---\n").tags)
        assertEquals("---\ntags: [a, b]\nx: 1\n---\n", edit("---\ntags: [a]\nx: 1\n---\n", Edit(tags = listOf("a", "b"))))
        assertEquals("---\nx: 1\ntags:\n  - casa\n  - \"1\"\n---\nciao", edit("---\nx: 1\n---\nciao", Edit(tags = listOf("casa", "1"))))
        assertEquals("---\nx: 1\n---\n", edit("---\ntags:\n  - a\nx: 1\n---\n", Edit(tags = emptyList())))
        assertEquals("casa-al-mare", MdDoc.cleanTag(" #casa al, mare "))
        assertEquals("a/b", MdDoc.cleanTag("a/b"))
    }

    @Test fun colorPinArchiveDoNotTouchModified() {
        val raw = "---\nmodified: 2020-01-02T10:00:00\n---\nx\n"
        assertEquals("---\nmodified: 2020-01-02T10:00:00\ncolor: mint\npinned: true\n---\nx\n", edit(raw, Edit(color = "mint", pinned = true)))
        assertEquals(raw, edit("---\nmodified: 2020-01-02T10:00:00\ncolor: mint\npinned: true\n---\nx\n", Edit(color = "default", pinned = false)))
        // Un colore che non conosciamo resta.
        val css = "---\ncolor: \"#ff0000\"\n---\nx"
        assertNull(MdDoc.parse(css).color)
        assertEquals(css, edit(css, Edit(color = "default")))
    }

    @Test fun titlesThatAFileNameCannotHold() {
        val raw = MdDoc.create(Edit(title = "Cosa fare? \"Subito\"", text = "x"), false, now).raw
        val stem = Names.sanitize("Cosa fare? \"Subito\"")
        assertEquals("Cosa fare Subito", stem)
        assertEquals("Cosa fare? \"Subito\"", MdDoc.parse(raw).title(stem))
        assertEquals("Cosa fare? \"Subito\"", MdDoc.parse(raw).title("$stem 2"))
        assertEquals("Altro", MdDoc.parse(raw).title("Altro"))
        assertFalse(edit(raw, Edit(title = "Semplice"), stem).contains("title:"))
    }

    @Test fun namesAreSafe() {
        assertEquals("a b", Names.sanitize("../a/b"))
        assertEquals("_con", Names.sanitize("con"))
        assertEquals("", Names.sanitize("???"))
        val long = Names.sanitize("🛒è".repeat(200))
        assertTrue(long.toByteArray().size <= 180)
        assertEquals(long, String(long.toByteArray()))
        assertNull(Names.original(Names.sanitize("x.sync-conflict-20250101-101010-ABCDEFG") + ".md"))
        assertEquals("d/x.md", Names.original("d/x.sync-conflict-20250101-101010-ABCDEFG.md"))
        assertEquals("d/x.md", Names.original(Names.conflict("d/x.md", now)))
        assertEquals("latte", Names.derive("- [ ] latte\n- [ ] pane", "Lista", now))
        assertTrue(Names.derive("\n", "Nota", now).startsWith("Nota 2025"))
    }

    @Test fun datesKeepTheirShape() {
        assertEquals("2025-12-25", Dates.like("2020-01-01", now)!!.take(10))
        assertEquals(16, Dates.like("2020-01-01 10:20", now)!!.length)
        assertTrue(Dates.like("2020-01-01T10:20:30Z", now)!!.endsWith("Z"))
        assertNull(Dates.like("ieri", now))
        assertEquals("---\nmodified: ieri\n---\nb", edit("---\nmodified: ieri\n---\na", Edit(text = "b")))
    }

    @Test fun toggleHitsOnlyTheBox() {
        val t = "testo\n  - [ ] uno\n"
        assertEquals(11 to 'x', MdDoc.toggleAt(t, 10))
        assertNull(MdDoc.toggleAt(t, 2))
        assertNull(MdDoc.toggleAt(t, 15))
        for (i in -0..t.length + 2) MdDoc.toggleAt(t, i)
        assertNull(MdDoc.toggleAt("", 0))
    }

    @Test(timeout = 20_000) fun largeFiles() {
        val raw = buildString { append("---\nx: 1\n---\n"); repeat(9_000) { append("riga numero $it con un po' di testo 🛒\n") } }
        val d = MdDoc.parse(raw)
        assertEquals(raw, d.raw)
        val text = d.text.replace("numero 4500 ", "NUMERO 4500 ")
        assertEquals(raw.replace("numero 4500 ", "NUMERO 4500 "), d.withText(text).raw)
        // Tutto diverso: niente confronto riga per riga, ma il risultato è giusto.
        assertEquals("---\nx: 1\n---\n" + "z\n".repeat(9000), d.withText("z\n".repeat(9000).trimEnd()).raw)
        val list = (0 until 4000).joinToString("") { "- [ ] voce $it\n" }
        val l = MdDoc.parse(list)
        assertEquals(list.replace("- [ ] voce 77\n", "- [x] voce 77\n"), l.withTasks(l.tasks.map { if (it.body == "voce 77") it.copy(checked = true) else it }).raw)
    }
}
