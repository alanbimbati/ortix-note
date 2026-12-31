package it.ortix.note

import it.ortix.note.core.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class EngineTest {
    private val b = Bench()
    @After fun end() = b.close()

    private fun note(title: String, text: String) = b.engine.create(Edit(title = title, text = text), false).also { b.engine.push(it) }

    /** Aggiornamento con note rimaste solo nell'app, verso una cartella che ne ha già: niente perso, niente doppio. */
    @Test fun notesOnlyInTheAppMoveInWithoutDuplicates() {
        b.engine.folder = null
        val same = b.engine.create(Edit(title = "Uguale", text = "gia la"), false)
        val mine = b.engine.create(Edit(title = "Mia", text = "solo qui"), false)
        val clash = b.engine.create(Edit(title = "Nome", text = "il mio"), false)
        b.outside("Uguale.md", b.index.get(same)!!.text)
        b.outside("Nome.md", "il loro")
        b.engine.use(b.disk, true); b.engine.scan(); b.engine.allowWrites(); b.engine.scan()
        assertEquals(3, b.files().count { it != "Nome.md" })
        assertEquals("il loro", b.text("Nome.md"))
        assertEquals("Uguale.md", b.index.get(same)!!.path)
        assertEquals("Mia.md", b.index.get(mine)!!.path)
        assertTrue(b.text(b.index.get(clash)!!.path!!).contains("il mio"))
        assertEquals(4, b.index.all().size)
        assertTrue(b.index.all().none { it.dirty })
    }

    @Test fun createEditRestart() {
        val id = note("Idee", "uno")
        assertEquals(listOf("Idee.md"), b.files())
        assertTrue(b.engine.edit(id, Edit(text = "uno\ndue")))
        b.engine.push(id)
        assertTrue(b.text("Idee.md").endsWith("---\nuno\ndue\n") || b.text("Idee.md").endsWith("---\nuno\ndue"))
        b.restart(); b.disk.written.clear(); b.engine.scan()
        assertEquals("uno\ndue", MdDoc.parse(b.index.get(id)!!.text).text)
        assertTrue(b.disk.written.isEmpty())
    }

    @Test fun existingFolderIsNotTouched() {
        val vault = mapOf("a.md" to "---\nx: 1\n---\ntesto", "sotto/b.md" to "- [ ] x\r\n", "sotto/c.txt" to "no", ".obsidian/d.md" to "no", ".trash/vecchia.md" to "no", ".stfolder/e.md" to "no")
        vault.forEach { (p, t) -> b.outside(p, t) }
        val times = vault.keys.associateWith { b.disk.file(it).lastModified() }
        b.engine.readOnly = true
        repeat(3) { b.engine.scan() }
        assertEquals(setOf("a.md", "sotto/b.md"), b.index.all().map { it.path }.toSet())
        assertFalse(b.engine.edit(b.id("a.md"), Edit(text = "testo", pinned = false)))
        assertTrue(b.engine.readOnly)
        vault.forEach { (p, t) -> assertEquals(t, b.text(p)); assertEquals(times[p], b.disk.file(p).lastModified()) }
        assertEquals(vault.keys.sorted(), b.files())
        // La prima modifica scrive solo quella nota.
        b.engine.edit(b.id("sotto/b.md"), Edit(tasks = listOf(Task("x", true, 0)))); b.engine.push(b.id("sotto/b.md")); b.engine.scan()
        assertEquals(listOf("sotto/b.md"), b.disk.written)
        assertEquals("- [x] x\r\n", b.text("sotto/b.md"))
    }

    @Test fun notUtf8AndHugeFilesAreLeftAlone() {
        val latin = byteArrayOf(0x63, 0xE8.toByte(), 0x0A)
        b.outside("latin.md", latin); b.outside("enorme.md", "x".repeat(800_000)); b.outside("nullo.md", "a\u0000b")
        b.engine.scan()
        assertEquals(Problem.NOT_TEXT, b.index.get(b.id("latin.md"))!!.problem)
        assertEquals(Problem.TOO_BIG, b.index.get(b.id("enorme.md"))!!.problem)
        for (r in b.index.all()) assertFalse(b.engine.edit(r.id, Edit(text = "no")))
        assertArrayEquals(latin, b.disk.file("latin.md").readBytes())
        assertThrows(TooLong::class.java) { b.engine.create(Edit(text = "è".repeat(400_000)), false) }
    }

    @Test fun externalChange() {
        val id = note("N", "a\nb\nc")
        b.outside("N.md", b.text("N.md").replace("b", "B"))
        assertTrue(id in b.engine.scan().changed)
        assertEquals("a\nB\nc", MdDoc.parse(b.index.get(id)!!.text).text)
    }

    @Test fun externalChangeWhileEditing() {
        val id = note("N", "a\nb\nc\nd\ne")
        b.engine.edit(id, Edit(text = "a\nb\nc\nd\nE"))
        b.outside("N.md", b.text("N.md").replace("\na\n", "\nA\n"))
        b.engine.push(id)
        assertEquals("A\nb\nc\nd\nE", MdDoc.parse(b.text("N.md")).text)
        assertEquals(listOf("N.md"), b.files())
    }

    @Test fun clashBecomesACopyAndAsks() {
        val id = note("N", "a\nb\nc")
        b.engine.edit(id, Edit(text = "a\nQUI\nc"))
        b.outside("N.md", b.text("N.md").replace("\nb\n", "\nLA\n"))
        b.engine.push(id); b.engine.scan()
        assertEquals("a\nLA\nc", MdDoc.parse(b.text("N.md")).text)
        val rec = b.index.get(id)!!
        assertEquals(1, rec.copies.size)
        assertEquals("a\nQUI\nc", MdDoc.parse(b.text(rec.copies[0])).text)
        assertFalse(b.engine.mergeCopies(id))
        b.engine.resolve(id, rec.copies[0], Choice.BOTH_IN_ONE)
        val t = MdDoc.parse(b.text("N.md")).text.lines()
        assertTrue("QUI" in t && "LA" in t)
        assertTrue(b.index.get(id)!!.copies.isEmpty())
        assertTrue(b.files().any { it.startsWith(".trash/Ortix Note/N.sync-conflict") })
    }

    @Test fun discardedCopyIsInTheTrashAndCanComeBack() {
        val id = note("N", "a\nb\nc")
        val copy = "N.sync-conflict-20261225-101010-ABCDEFG.md"
        b.outside(copy, b.text("N.md").replace("\nb\n", "\nALTRO\n")); b.engine.scan()
        b.engine.resolve(id, copy, Choice.MAIN)
        val lost = b.index.all().single { it.trashed }
        assertTrue("ALTRO" in lost.text)
        b.engine.restore(lost.id); b.engine.push(lost.id); b.engine.scan()
        // Torna a essere un'altra versione della nota: l'app chiede di nuovo.
        assertEquals(1, b.index.get(id)!!.copies.size)
        b.engine.resolve(id, b.index.get(id)!!.copies[0], Choice.MAIN)
        for (r in b.index.all().filter { it.trashed }) { b.engine.purge(r.id); b.engine.push(r.id) }
        b.engine.scan()
        assertEquals(listOf("N.md"), b.files())
    }

    @Test fun openEditorMeetsAScannedChange() {
        val id = note("N", "a\nb\nc\nd\ne")
        val base = b.index.get(id)!!.text
        b.outside("N.md", b.text("N.md").replace("\na\n", "\nA\n")); b.engine.scan()
        b.engine.edit(id, Edit(text = "a\nb\nc\nd\nE"), base); b.engine.push(id)
        assertEquals("A\nb\nc\nd\nE", MdDoc.parse(b.text("N.md")).text)
        // Stessa riga: nessuna delle due versioni va persa.
        val base2 = b.index.get(id)!!.text
        b.outside("N.md", b.text("N.md").replace("\nc\n", "\nfuori\n")); b.engine.scan()
        b.engine.edit(id, Edit(text = "A\nb\nqui\nd\nE"), base2); b.engine.push(id)
        val all = b.files().filter { !it.startsWith(".") }.joinToString("\n") { b.text(it) }
        assertTrue("fuori" in all && "qui" in all)
        assertEquals(1, b.index.get(id)!!.copies.size)
    }

    @Test fun conflictCopiesOfTouchedNotesUnite() {
        val id = b.engine.create(Edit(title = "Spesa", tasks = listOf(Task("latte", false), Task("pane", false))), true)
        b.engine.push(id)
        b.outside("Spesa.sync-conflict-20251225-101010-ABCDEFG.md", b.text("Spesa.md").replace("[ ] pane", "[x] pane") + "\n- [ ] uova")
        b.engine.scan()
        assertEquals(listOf("latte" to false, "pane" to true, "uova" to false), MdDoc.parse(b.text("Spesa.md")).tasks.map { it.body to it.checked })
        assertEquals(listOf(".trash/Ortix Note/Spesa.sync-conflict-20251225-101010-ABCDEFG.md", "Spesa.md"), b.files())
        assertEquals(listOf(id), b.index.all().filter { !it.trashed }.map { it.id })
    }

    @Test fun copiesOfUntouchedNotesWaitForTheUser() {
        b.outside("N.md", "a\n"); b.outside("N.sync-conflict-20251225-101010-ABCDEFG.md", "a\nb\n")
        b.engine.scan(); b.engine.scan()
        assertTrue(b.disk.written.isEmpty()); assertEquals(2, b.files().size)
        val id = b.id("N.md")
        assertEquals(1, b.index.get(id)!!.copies.size)
        assertTrue(b.engine.mergeCopies(id))
        assertEquals("a\nb\n", b.text("N.md"))
    }

    @Test fun everyChoiceKeepsTheOtherVersionSomewhere() {
        for (c in Choice.entries) {
            val copy = "$c.sync-conflict-20251225-101010-ABCDEFG.md"
            b.outside("$c.md", "uno\n"); b.outside(copy, "due\n"); b.engine.scan()
            b.engine.resolve(b.id("$c.md"), copy, c)
            val all = b.files().filter { c.name in it }.map { it to b.text(it) }
            assertTrue("$c $all", all.any { "uno" in it.second } && all.any { "due" in it.second })
            assertEquals(when (c) { Choice.COPY -> "due\n"; Choice.BOTH_IN_ONE -> b.text("$c.md"); else -> "uno\n" }, b.text("$c.md"))
            assertFalse(b.disk.file(copy).exists())
        }
        b.engine.scan(); assertTrue(b.index.all().all { it.copies.isEmpty() })
    }

    @Test fun orphanCopyIsANote() {
        b.outside("Sola.sync-conflict-20251225-101010-ABCDEFG.md", "testo"); b.engine.scan()
        assertEquals(1, b.index.all().size)
    }

    @Test fun trashRestorePurge() {
        b.outside("sotto/N.md", "x"); b.engine.scan()
        val id = b.id("sotto/N.md")
        b.engine.purge(id); assertNotNull(b.index.get(id))
        b.engine.trash(id); b.engine.push(id)
        assertEquals(listOf(".trash/Ortix Note/sotto/N.md"), b.files())
        b.engine.scan(); assertTrue(b.index.get(id)!!.trashed)
        b.outside("sotto/N.md", "nuova"); b.engine.scan()
        b.engine.restore(id); b.engine.push(id)
        assertEquals("x", b.text("sotto/N 2.md")); assertEquals("nuova", b.text("sotto/N.md"))
        b.engine.trash(id); b.engine.push(id); b.engine.emptyTrash()
        assertNull(b.index.get(id)); assertEquals(listOf("sotto/N.md"), b.files())
    }

    @Test fun folderDisappears() {
        val id = note("N", "a"); b.outside("altra.md", "z"); b.engine.scan()
        b.disk.gone = true
        assertThrows(FolderGone::class.java) { b.engine.scan() }
        b.engine.edit(id, Edit(text = "a\nb"))
        assertThrows(FolderGone::class.java) { b.engine.push(id) }
        assertEquals(2, b.index.all().size)
        b.restart(); b.disk.gone = false; b.engine.scan()
        assertEquals("a\nb", MdDoc.parse(b.text("N.md")).text); assertEquals(2, b.index.all().size)
    }

    @Test fun emptiedFolderAsksFirst() {
        repeat(4) { note("n$it", "testo $it") }
        b.root.listFiles()!!.forEach { it.delete() }
        assertEquals(4, b.engine.scan().missing); assertEquals(4, b.index.all().size)
        b.engine.rewriteMissing()
        assertEquals(4, b.files().size); assertEquals("testo 2", MdDoc.parse(b.text("n2.md")).text)
        b.root.listFiles()!!.forEach { it.delete() }
        b.engine.scan(true); assertTrue(b.index.all().isEmpty())
    }

    @Test fun singleDeletionOutsideIsFollowed() {
        val id = note("a", "1"); note("b", "2"); b.disk.file("a.md").delete(); b.engine.scan()
        assertNull(b.index.get(id)); assertEquals(1, b.index.all().size)
    }

    @Test fun deletedOutsideWhileEditing() {
        val id = note("a", "1"); b.engine.edit(id, Edit(text = "2")); b.disk.file("a.md").delete(); b.engine.scan()
        assertEquals("2", MdDoc.parse(b.text("a.md")).text); assertEquals("a.md", b.index.get(id)!!.path)
    }

    @Test fun renamedOutsideKeepsItsId() {
        val id = note("a", "testo"); b.disk.file("a.md").renameTo(b.disk.file("z.md")); b.engine.scan()
        assertEquals("z.md", b.index.get(id)!!.path)
    }

    @Test fun titleRenamesTheFile() {
        val id = note("a", "x"); b.outside("Esiste.md", "y"); b.engine.scan()
        b.engine.edit(id, Edit(title = "Esiste")); b.engine.push(id)
        assertEquals(listOf("Esiste 2.md", "Esiste.md"), b.files()); assertEquals("y", b.text("Esiste.md"))
        b.engine.edit(id, Edit(title = "esiste 2")); b.engine.push(id)
        assertEquals(listOf("Esiste.md", "esiste 2.md"), b.files())
    }

    @Test fun powerLossAtEveryByte() {
        val id = note("N", "abcdef\nseconda riga")
        val old = b.text("N.md")
        for (n in 0..old.length + 12) {
            b.outside("N.md", old); b.engine.scan()
            b.engine.edit(id, Edit(text = "ABC\nseconda riga più lunga $n"))
            b.disk.tear = n
            try { b.engine.push(id); fail() } catch (_: DiskFolder.Off) {}
            b.restart(); b.engine.scan()
            assertEquals("byte $n", "ABC\nseconda riga più lunga $n", MdDoc.parse(b.text("N.md")).text)
            assertEquals("byte $n", listOf("N.md"), b.files())
        }
    }

    @Test fun powerLossWhileCreating() {
        for (n in listOf(0, 1, 20, 60)) {
            val id = b.engine.create(Edit(title = "C$n", text = "contenuto"), false)
            b.disk.tear = n
            try { b.engine.push(id); fail() } catch (_: DiskFolder.Off) {}
            b.restart(); b.engine.scan()
            assertEquals("contenuto", MdDoc.parse(b.text("C$n.md")).text)
            assertEquals(1, b.files().count { it.startsWith("C$n") }); assertEquals(1, b.index.all().count { it.place.startsWith("C$n") })
        }
    }

    @Test fun failedWriteIsRetried() {
        val id = note("N", "a"); b.engine.edit(id, Edit(text = "b")); b.disk.failWrites = true
        assertEquals(1, b.engine.scan().pending); b.disk.failWrites = false
        assertEquals(0, b.engine.scan().pending); assertEquals("b", MdDoc.parse(b.text("N.md")).text)
    }

    @Test fun savingDuringAScanIsNotMistakenForADeletion() {
        val id = note("N", "a")
        var new = 0L
        b.disk.whileListing = { b.disk.whileListing = {}; b.engine.edit(id, Edit(text = "b")); b.engine.push(id); new = note("Nuova", "z") }
        b.engine.scan()
        assertEquals("b", MdDoc.parse(b.index.get(id)!!.text).text); assertNotNull(b.index.get(new)); assertEquals(2, b.index.all().size)
    }

    @Test fun twoPhonesConverge() {
        val o = Bench()
        try {
            val a = "- [ ] latte\n- [x] pane\n"; val c = "- [ ] latte\n- [ ] mele\n"; val name = "S.sync-conflict-20251225-101010-ABCDEFG.md"
            b.outside("S.md", a); b.outside(name, c); o.outside("S.md", c); o.outside(name, a)
            for (x in listOf(b, o)) { x.engine.scan(); assertTrue(x.engine.mergeCopies(x.id("S.md"))) }
            assertEquals(b.text("S.md"), o.text("S.md"))
        } finally { o.close() }
    }

    @Test fun withoutAFolderThenWithOne() {
        b.engine.folder = null
        val id = b.engine.create(Edit(title = "Sul telefono", text = "x"), false)
        b.engine.push(id); b.engine.scan(); assertTrue(b.files().isEmpty())
        b.outside("mia.md", "y")
        b.engine.use(b.disk, true); b.engine.scan(); assertEquals(listOf("mia.md"), b.files())
        b.engine.allowWrites(); b.engine.scan(); assertEquals(listOf("Sul telefono.md", "mia.md"), b.files())
        // Altra cartella: il già scritto resta dov'è, il non scritto segue.
        b.engine.edit(id, Edit(text = "non scritto"))
        val o = Bench()
        try { b.engine.use(o.disk, false); b.engine.scan(); assertEquals(listOf("Sul telefono.md"), o.files()); assertEquals(listOf("Sul telefono.md", "mia.md"), b.files()) } finally { o.close() }
    }

    @Test fun widgetCheckFollowsTheText() {
        val id = b.engine.create(Edit(title = "L", tasks = listOf(Task("a", false), Task("b", false))), true); b.engine.push(id)
        b.outside("L.md", b.text("L.md").replace("- [ ] a\n", "")); b.engine.scan()
        assertTrue(b.engine.check(id, 1, "b", true)); b.engine.push(id)
        assertTrue("- [x] b" in b.text("L.md")); assertFalse(b.engine.check(id, 0, "a", true))
    }

    @Test(timeout = 30_000) fun manyNotes() {
        repeat(3000) { b.outside("d${it % 20}/nota $it.md", "testo $it\n") }
        b.engine.scan(); assertEquals(3000, b.index.all().size)
        val t = System.nanoTime(); b.engine.scan(); assertTrue(System.nanoTime() - t < 3_000_000_000)
        assertTrue(b.disk.written.isEmpty())
    }
}
