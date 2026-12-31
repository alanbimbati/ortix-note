package it.ortix.note.core

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** La cartella non risponde: spostata, eliminata, smontata o senza permesso. Nessun dato va dedotto da questo. */
class FolderGone(message: String, cause: Throwable? = null) : Exception(message, cause)

class WriteFailed(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Oltre il limite: il testo resta dov'è, nell'editor. */
class TooLong : Exception("Nota troppo lunga")

data class Entry(val path: String, val size: Long, val modified: Long)

/** La cartella delle note. I percorsi sono relativi e usano `/`. Ogni metodo può lanciare [FolderGone]. */
interface NoteFolder {
    /** Le note visibili, in tutte le sottocartelle non nascoste, più quelle nel nostro cestino. */
    fun list(): List<Entry>
    fun stat(path: String): Entry?
    fun read(path: String): ByteArray?
    /** Crea un file nuovo e restituisce il percorso effettivo. Non sovrascrive mai. */
    fun create(path: String, bytes: ByteArray): String
    fun overwrite(path: String, bytes: ByteArray)
    /** Sposta o rinomina, e restituisce il percorso effettivo. Non sovrascrive mai. */
    fun move(from: String, to: String): String
    fun delete(path: String)
}

enum class Problem { NONE, TOO_BIG, NOT_TEXT }

/**
 * Una nota nell'indice. [raw] è l'ultimo contenuto visto su disco, [pending] quello da scrivere, [target] il percorso voluto.
 */
data class Rec(
    val id: Long = 0,
    val path: String? = null,
    val target: String? = null,
    val raw: String = "",
    val pending: String? = null,
    val size: Long = 0,
    val modified: Long = 0,
    /** L'utente l'ha creata o modificata da qui: solo queste note si possono unire da sole. */
    val touched: Boolean = false,
    /** Una scrittura è cominciata: se il file risulta a metà, siamo stati noi. */
    val writing: Boolean = false,
    val purge: Boolean = false,
    val problem: Problem = Problem.NONE,
    val copies: List<String> = emptyList(),
) {
    val text get() = pending ?: raw
    /** Dove l'utente la vede, anche se lo spostamento non è ancora avvenuto. */
    val place get() = target ?: path!!
    val dirty get() = pending != null || path == null || (target != null && target != path) || purge
    val trashed get() = Names.inTrash(place)
}

interface Index {
    fun all(): List<Rec>
    fun get(id: Long): Rec?
    /** Inserisce (id 0) o aggiorna, e restituisce l'id. */
    fun put(rec: Rec): Long
    fun remove(id: Long)
    /** Molte scritture insieme. Mai attorno a scritture nella cartella: lì ogni passo deve essere già salvato. */
    fun batch(block: () -> Unit) = block()
}

class ScanResult(val changed: Set<Long>, val missing: Int, val pending: Int)

enum class Choice { MAIN, COPY, BOTH_IN_ONE, SEPARATE }

/**
 * Tiene allineati indice e cartella. Regole: un file si riscrive solo per una modifica dell'utente; prima di scrivere si
 * rilegge; dopo aver scritto si confronta; una cartella che non risponde non cancella nulla.
 */
class Engine(private val index: Index, private val clock: () -> Long = System::currentTimeMillis) {
    /** Null: nessuna cartella scelta, le note restano nell'indice. */
    var folder: NoteFolder? = null
    /** Cartella che aveva già dei file: non si scrive finché l'utente non modifica una nota. */
    var readOnly = false
    var onWritable: () -> Unit = {}
    var fallbackNote = "Nota"
    var fallbackList = "Lista"

    /** Una lettura alla volta; il monitor di questo oggetto protegge invece l'indice e le scritture. */
    private val reading = Any()
    /** Cambia a ogni scrittura nella cartella: un elenco letto prima non vale più. */
    @Volatile private var writes = 0

    // --- modifiche dell'utente ---

    @Synchronized
    fun create(e: Edit, list: Boolean): Long {
        val now = clock()
        val title = e.title?.trim().orEmpty()
        val doc = MdDoc.create(Edit(title.ifEmpty { null }, e.text, e.tasks, e.tags?.ifEmpty { null }, e.color, e.pinned, e.archived), list, now)
        val stem = Names.sanitize(title).ifEmpty { if (list) Names.derive("", fallbackList, now) else Names.derive(doc.text, fallbackNote, now) }
        fits(doc.raw)
        writable()
        return index.put(Rec(target = free(stem + Names.EXT, null), pending = doc.raw, touched = true, modified = now))
    }

    private fun fits(raw: String) { if (raw.length > MAX_SIZE || raw.toByteArray().size > MAX_SIZE) throw TooLong() }

    /**
     * Applica le modifiche. [base] è il testo da cui è partito l'editor: se nel frattempo la nota è cambiata, le due
     * versioni si uniscono. Vero se qualcosa è cambiato davvero.
     */
    @Synchronized
    fun edit(id: Long, e: Edit, base: String? = null): Boolean {
        val rec = index.get(id) ?: return false
        if (rec.problem != Problem.NONE || rec.purge) return false
        val stem = Names.stem(rec.place)
        val doc = MdDoc.parse(base ?: rec.text)
        val title = e.title?.trim()?.takeIf { it.isNotEmpty() && it != doc.title(stem) }
        val new = doc.edit(Edit(title, e.text, e.tasks, e.tags, e.color, e.pinned, e.archived), stem, clock())
        val name = title?.let(Names::sanitize)?.takeIf { it.isNotEmpty() && it != stem }
        val still = base == null || base == rec.text
        if ((new.raw == rec.text || (!still && new.raw == base)) && name == null) return false
        fits(new.raw)
        val target = if (name == null) rec.target else free(Names.join(Names.dir(rec.place), name + Names.EXT), rec)
        val now = rec.copy(target = target, touched = true)
        val merged = if (still) new.raw else Merge.three(base!!, new.raw, rec.text)
        merged?.let(::fits)
        writable()
        when {
            merged != null -> index.put(now.copy(pending = merged.takeIf { rec.path == null || it != rec.raw }))
            // Dubbio: alla prossima scrittura il file, diverso da [base], resta com'è e questa versione diventa una copia.
            rec.pending == null -> index.put(now.copy(raw = base!!, pending = new.raw))
            else -> index.put(Rec(target = free(rec.place, null), pending = new.raw, touched = true, modified = clock()))
        }
        return true
    }

    /** Spunta la voce [at], se è ancora quella con quel testo; altrimenti la prima con lo stesso testo. */
    @Synchronized
    fun check(id: Long, at: Int, body: String, checked: Boolean): Boolean {
        val tasks = MdDoc.parse(index.get(id)?.text ?: return false).tasks
        val i = if (tasks.getOrNull(at)?.body == body) at else tasks.indexOfFirst { it.body == body }
        if (i < 0) return false
        return edit(id, Edit(tasks = tasks.mapIndexed { n, t -> if (n == i) t.copy(checked = checked) else t }))
    }

    @Synchronized
    fun duplicate(id: Long): Long? {
        val rec = index.get(id)?.takeIf { it.problem == Problem.NONE } ?: return null
        writable()
        return index.put(Rec(target = free(rec.place, null), pending = rec.text, touched = true, modified = clock()))
    }

    @Synchronized
    fun trash(id: Long) {
        val rec = index.get(id) ?: return
        if (rec.trashed) return
        writable()
        index.put(rec.copy(target = free(Names.join(Names.TRASH, rec.place), rec)))
    }

    @Synchronized
    fun restore(id: Long) {
        val rec = index.get(id) ?: return
        if (!rec.trashed) return
        writable()
        index.put(rec.copy(target = free(rec.place.removePrefix(Names.TRASH + "/"), rec)))
    }

    /** Eliminazione definitiva: solo per ciò che è già nel cestino. */
    @Synchronized
    fun purge(id: Long) {
        val rec = index.get(id)?.takeIf { it.trashed } ?: return
        writable()
        if (rec.path == null) index.remove(id) else index.put(rec.copy(purge = true, pending = null))
    }

    private fun writable() {
        if (readOnly) { readOnly = false; onWritable() }
    }

    private fun free(path: String, own: Rec?): String {
        val taken = HashSet<String>()
        for (r in index.all()) if (r.id != own?.id || own == null) { r.path?.let { taken += Names.fold(it) }; r.target?.let { taken += Names.fold(it) } }
        return Names.unique(path) { Names.fold(it) in taken }
    }

    // --- cartella ---

    /** Porta sul disco la nota [id], se si può. */
    @Synchronized
    fun push(id: Long) {
        val f = folder ?: return
        if (readOnly) return
        index.get(id)?.takeIf { it.dirty }?.let { push(f, it) }
    }

    private fun push(f: NoteFolder, start: Rec) {
        writes++
        var rec = start
        if (rec.purge) {
            rec.path?.takeIf(Names::inTrash)?.let(f::delete)
            index.remove(rec.id)
            return
        }
        if (rec.path == null) { create(f, rec, rec.target!!); return }
        if (rec.pending != null) {
            rec = content(f, rec) ?: return
        }
        val to = rec.target
        if (to != null) {
            if (to != rec.path) {
                val from = rec.path!!
                if (f.stat(from) == null) throw WriteFailed("Il file non c'è più: $from")
                val twoSteps = Names.fold(to) == Names.fold(from)
                val now = if (twoSteps) {
                    // Cambiano solo maiuscole e minuscole: per Android è lo stesso file.
                    val step = f.move(from, Names.join(Names.dir(to), Names.stem(to) + " (rinomina)" + Names.EXT))
                    index.put(rec.copy(path = step))
                    f.move(step, to)
                } else f.move(from, Names.unique(to) { f.stat(it) != null })
                val e = f.stat(now)
                rec = rec.copy(path = now, size = e?.size ?: rec.size, modified = e?.modified ?: rec.modified)
            }
            index.put(rec.copy(target = null))
        }
    }

    private fun create(f: NoteFolder, rec: Rec, want: String): Rec {
        val bytes = rec.text.toByteArray()
        val there = if (rec.writing) f.read(want) else null
        val path = if (there != null && starts(bytes, there)) {
            // Interrotti mentre lo si creava: è il nostro file.
            if (!there.contentEquals(bytes)) f.overwrite(want, bytes)
            want
        } else {
            val free = Names.unique(want) { f.stat(it) != null }
            index.put(rec.copy(target = free, writing = true))
            f.create(free, bytes)
        }
        val done = written(f, rec.copy(path = path, target = null), bytes)
        index.put(done)
        return done
    }

    /** Scrive [Rec.pending], unendo ciò che nel frattempo è cambiato fuori. Null se la nota è finita altrove. */
    private fun content(f: NoteFolder, rec: Rec): Rec? {
        val path = rec.path!!
        val ours = rec.pending!!
        val bytes = ours.toByteArray()
        val old = rec.raw.toByteArray()
        val disk = f.read(path)
        if (disk == null) {
            // Eliminato fuori mentre qui si scriveva: il testo vince.
            create(f, rec.copy(path = null, target = rec.place, writing = false), rec.place)
            return null
        }
        if (disk.contentEquals(bytes)) return written(f, rec, bytes).also { index.put(it) }
        if (disk.contentEquals(old) || (rec.writing && torn(disk, old, bytes))) return put(f, rec, bytes)
        val theirs = decode(disk)
        val merged = theirs?.let { Merge.three(rec.raw, ours, it) }
        if (merged != null) return put(f, rec, merged.toByteArray())
        // Dubbio: il file resta com'è fuori, la nostra versione diventa una copia in conflitto.
        val copy = f.create(Names.unique(Names.conflict(path, clock())) { f.stat(it) != null }, bytes)
        if (f.read(copy)?.contentEquals(bytes) != true) throw WriteFailed("Copia non riuscita: $copy")
        val e = f.stat(path)
        val now = rec.copy(raw = theirs ?: "", pending = null, writing = false, problem = if (theirs == null) problem(disk) else Problem.NONE,
            size = e?.size ?: disk.size.toLong(), modified = e?.modified ?: 0, copies = rec.copies + copy)
        index.put(now)
        return now
    }

    private fun put(f: NoteFolder, rec: Rec, bytes: ByteArray): Rec {
        index.put(rec.copy(writing = true))
        f.overwrite(rec.path!!, bytes)
        return written(f, rec, bytes).also { index.put(it) }
    }

    private fun written(f: NoteFolder, rec: Rec, bytes: ByteArray): Rec {
        if (f.read(rec.path!!)?.contentEquals(bytes) != true) throw WriteFailed("Il file riletto è diverso: ${rec.path}")
        val e = f.stat(rec.path)
        return rec.copy(raw = String(bytes), pending = null, writing = false, size = e?.size ?: bytes.size.toLong(), modified = e?.modified ?: 0)
    }

    /**
     * Confronta la cartella con l'indice. Con [acceptMissing] accetta che siano sparite tutte le note; altrimenti, se
     * accade, non toglie nulla e lo segnala in [ScanResult.missing].
     */
    fun scan(acceptMissing: Boolean = false): ScanResult = synchronized(reading) {
        val f = folder ?: return ScanResult(emptySet(), 0, 0)
        // La parte lunga, elencare e leggere, si fa senza fermare chi scrive.
        val before = writes
        val entries = f.list()
        val known = index.all().filter { it.path != null }.associateBy { it.path!! }
        val read = HashMap<String, Rec>()
        for (e in entries) if (known[e.path].let { it == null || it.size != e.size || it.modified != e.modified }) load(f, e)?.let { read[e.path] = it }
        synchronized(this) {
            if (folder !== f) return ScanResult(emptySet(), 0, 0)
            apply(f, if (before == writes) entries else f.list(), read, acceptMissing)
        }
    }

    private fun apply(f: NoteFolder, entries: List<Entry>, read: Map<String, Rec>, acceptMissing: Boolean): ScanResult {
        fun load(e: Entry) = read[e.path]?.takeIf { it.size == e.size && it.modified == e.modified } ?: load(f, e)
        val changed = HashSet<Long>()
        val present = entries.associateBy { it.path }
        val names = entries.associateBy { Names.fold(it.path) }

        val copies = HashMap<String, MutableList<String>>()
        val notes = ArrayList<Entry>()
        for (e in entries) {
            val of = Names.original(e.path)
            // Una copia senza la sua nota è l'unica rimasta: si mostra come nota.
            // Nel cestino una copia è una nota come le altre: si vede, si ripristina, si elimina.
            if (of == null || Names.inTrash(e.path)) notes += e
            else names[Names.fold(of)]?.let { copies.getOrPut(it.path) { ArrayList() } += e.path } ?: run { notes += e }
        }

        val known = index.all()
        val byPath = known.filter { it.path != null }.associateBy { it.path!! }
        // File che stavamo creando quando l'app è stata chiusa: li riprende la scrittura, non sono note nuove.
        val ours = index.all().filter { it.path == null && it.writing }.map { it.target }.toSet()
        val gone = byPath.values.filter { it.path !in present }.toMutableList()
        val fresh = ArrayList<Pair<Entry, Rec>>()
        for (e in notes) {
            val rec = byPath[e.path]
            if (rec == null) { if (e.path !in ours) load(e)?.let { fresh += e to it }; continue }
            if (rec.size == e.size && rec.modified == e.modified) continue
            val now = load(e) ?: continue
            if (rec.pending != null) continue
            if (now.raw != rec.raw || now.problem != rec.problem) changed += rec.id
            index.put(rec.copy(raw = now.raw, problem = now.problem, size = e.size, modified = e.modified))
        }

        // Stesso contenuto con un altro nome: è stata rinominata o spostata.
        val byText = gone.groupByTo(HashMap()) { it.raw }
        // Note rimaste solo nell'app che nella cartella ci sono già, identiche: si adotta il file invece di farne un doppione.
        val unwritten = known.filter { it.path == null && !it.writing && !it.purge && it.problem == Problem.NONE && !it.pending.isNullOrBlank() }
            .groupByTo(HashMap()) { it.pending!! }
        index.batch { for ((_, rec) in fresh) {
            val old = if (rec.problem == Problem.NONE && rec.raw.isNotBlank()) byText[rec.raw]?.removeFirstOrNull() else null
            if (old != null) {
                gone -= old
                index.put(old.copy(path = rec.path, target = old.target?.takeIf { it != rec.path && old.dirty }, size = rec.size, modified = rec.modified))
                changed += old.id
                continue
            }
            val same = unwritten[rec.raw]?.firstOrNull { Names.inTrash(it.place) == Names.inTrash(rec.path!!) }
            if (same != null) {
                unwritten[rec.raw]!!.remove(same)
                index.put(same.copy(path = rec.path, raw = rec.raw, pending = null, target = null, size = rec.size, modified = rec.modified))
                changed += same.id
            } else changed += index.put(rec)
        } }

        val lost = gone.filter { it.pending == null }
        val all = lost.size >= MASS && notes.isEmpty()
        if (!all || acceptMissing) for (r in lost) { index.remove(r.id); changed += r.id }

        for (r in index.all()) {
            val now = copies[r.path].orEmpty().sorted()
            if (now != r.copies) { index.put(r.copy(copies = now)); changed += r.id }
        }
        var pending = 0
        if (!readOnly) {
            for (r in index.all()) if (r.dirty) {
                try { push(f, r); changed += r.id } catch (_: WriteFailed) { pending++ }
            }
            for (r in index.all()) if (r.copies.isNotEmpty() && r.touched && !r.dirty) if (merge(f, r)) changed += r.id
        } else pending = index.all().count { it.dirty }
        return ScanResult(changed, if (all && !acceptMissing) lost.size else 0, pending)
    }

    /** Cambia cartella. Ciò che non era ancora stato scritto nella vecchia va nella nuova; il resto è già al sicuro là. */
    @Synchronized
    fun use(new: NoteFolder?, readOnly: Boolean) {
        writes++
        index.batch {
            for (r in index.all()) if (r.path != null) {
                if (r.pending != null) index.put(Rec(r.id, target = r.place, pending = r.text, touched = true, modified = r.modified))
                else index.remove(r.id)
            }
        }
        folder = new
        this.readOnly = readOnly
    }

    /** L'utente ha chiesto di scrivere nella cartella le note rimaste solo qui. */
    @Synchronized
    fun allowWrites() = writable()

    /** Le note sparite tutte insieme tornano nella cartella. */
    @Synchronized
    fun rewriteMissing() {
        val f = folder ?: return
        val present = f.list().map { it.path }.toSet()
        writes++
        writable()
        for (r in index.all()) if (r.path != null && r.path !in present && r.problem == Problem.NONE)
            index.put(r.copy(path = null, target = r.place, pending = r.text, writing = false))
        for (r in index.all()) if (r.path == null) push(f, r)
    }

    private fun load(f: NoteFolder, e: Entry): Rec? {
        val rec = Rec(path = e.path, size = e.size, modified = e.modified)
        if (e.size > MAX_SIZE) return rec.copy(problem = Problem.TOO_BIG)
        val bytes = f.read(e.path) ?: return null
        val text = decode(bytes) ?: return rec.copy(problem = problem(bytes))
        return rec.copy(raw = text)
    }

    // --- copie in conflitto ---

    /** Unisce le copie di una nota che l'utente ha chiesto di unire. Vero se non ne restano. */
    @Synchronized
    fun mergeCopies(id: Long): Boolean {
        val f = folder ?: return false
        val rec = index.get(id) ?: return false
        writable()
        writes++
        if (rec.dirty) push(f, rec)
        merge(f, index.get(id) ?: return false)
        return index.get(id)?.copies.isNullOrEmpty()
    }

    private fun merge(f: NoteFolder, start: Rec): Boolean {
        var rec = start
        var did = false
        for (copy in start.copies) {
            val main = f.read(rec.path!!)?.let(::decode) ?: continue
            val other = f.read(copy)?.let(::decode) ?: continue
            val merged = Merge.two(main, other) ?: continue
            rec = settle(f, rec, main, merged)
            discard(f, copy)
            rec = rec.copy(copies = rec.copies - copy)
            index.put(rec)
            did = true
        }
        return did
    }

    private fun settle(f: NoteFolder, rec: Rec, main: String, new: String): Rec {
        val r = rec.copy(raw = main)
        return if (new == main) r else put(f, r.copy(pending = new).also(index::put), new.toByteArray())
    }

    /** Anche una copia già unita passa dal cestino: non si butta nulla senza che l'utente lo dica. */
    private fun discard(f: NoteFolder, path: String) {
        f.move(path, Names.unique(Names.join(Names.TRASH, path)) { f.stat(it) != null })
    }

    /** I testi di nota e copia, per farli vedere. */
    @Synchronized
    fun versions(id: Long, copy: String): Pair<String, String>? {
        val f = folder ?: return null
        val rec = index.get(id) ?: return null
        return (f.read(rec.path ?: return null)?.let(::decode) ?: return null) to (f.read(copy)?.let(::decode) ?: return null)
    }

    fun resolve(id: Long, copy: String, choice: Choice): ScanResult {
        settleCopy(id, copy, choice)
        return scan()
    }

    @Synchronized
    private fun settleCopy(id: Long, copy: String, choice: Choice) {
        val f = folder ?: return
        writable()
        writes++
        index.get(id)?.takeIf { it.dirty }?.let { push(f, it) }
        val rec = index.get(id) ?: return
        val (main, other) = versions(id, copy) ?: return
        var now = rec.copy(touched = true)
        when (choice) {
            Choice.MAIN -> discard(f, copy)
            Choice.BOTH_IN_ONE -> { now = settle(f, now, main, Merge.both(main, other)); discard(f, copy) }
            Choice.COPY -> {
                val saved = f.create(Names.unique(Names.join(Names.TRASH, copy)) { f.stat(it) != null }, main.toByteArray())
                if (f.read(saved)?.contentEquals(main.toByteArray()) != true) throw WriteFailed("Copia non riuscita: $saved")
                now = settle(f, now, main, other)
                f.delete(copy)
            }
            Choice.SEPARATE -> f.move(copy, Names.unique(rec.path!!) { f.stat(it) != null })
        }
        index.put(now.copy(copies = now.copies - copy))
    }

    @Synchronized
    fun emptyTrash() {
        for (r in index.all()) if (r.trashed) purge(r.id)
        val f = folder ?: return
        writes++
        for (r in index.all()) if (r.purge) push(f, r)
        for (e in f.list()) if (Names.inTrash(e.path) && Names.original(e.path) != null) f.delete(e.path)
    }

    companion object {
        const val MAX_SIZE = 700_000L
        private const val MASS = 3

        /** Null se non è testo UTF-8, o se contiene byte nulli. */
        fun decode(bytes: ByteArray): String? {
            if (bytes.size > MAX_SIZE || bytes.any { it == 0.toByte() }) return null
            return try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: CharacterCodingException) { null }
        }

        private fun problem(bytes: ByteArray) = if (bytes.size > MAX_SIZE) Problem.TOO_BIG else Problem.NOT_TEXT

        private fun starts(whole: ByteArray, part: ByteArray) = part.size <= whole.size && part.indices.all { whole[it] == part[it] }

        /** Vero se [disk] è l'inizio di [new] seguito da niente o dal resto di [old]: una nostra scrittura interrotta. */
        internal fun torn(disk: ByteArray, old: ByteArray, new: ByteArray): Boolean {
            var k = 0
            while (k < disk.size && k < new.size && disk[k] == new[k]) k++
            if (k == disk.size) return true
            return disk.size == old.size && (k until disk.size).all { disk[it] == old[it] }
        }
    }
}
