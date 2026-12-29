package it.ortix.note

import it.ortix.note.core.*
import java.io.File
import java.nio.file.Files

/** Una cartella vera su disco, con i guasti che servono alle prove. */
class DiskFolder(val root: File) : NoteFolder {
    var gone = false
    /** Dopo questi byte la prossima scrittura si interrompe, come se il telefono si spegnesse. */
    var tear: Int? = null
    var failWrites = false
    val written = ArrayList<String>()
    /** Eseguito dentro [list], cioè mentre una scansione è in corso. */
    var whileListing: () -> Unit = {}

    class Off : RuntimeException("spento")

    private fun ok() { if (gone || !root.isDirectory) throw FolderGone("sparita") }
    fun file(p: String) = File(root, p)

    override fun list(): List<Entry> {
        ok()
        val out = ArrayList<Entry>()
        fun walk(d: File, dir: String) {
            for (f in d.listFiles()!!.sortedBy { it.name }) {
                val p = Names.join(dir, f.name)
                if (f.isDirectory) { if (!f.name.startsWith(".") || Names.TRASH == p || Names.TRASH.startsWith("$p/")) walk(f, p) }
                else if (Names.isNote(f.name) && (!p.startsWith(".trash/") || Names.inTrash(p))) out += Entry(p, f.length(), f.lastModified())
            }
        }
        walk(root, "")
        whileListing()
        return out
    }

    override fun stat(path: String): Entry? { ok(); return file(path).takeIf { it.isFile }?.let { Entry(path, it.length(), it.lastModified()) } }
    override fun read(path: String): ByteArray? { ok(); return file(path).takeIf { it.isFile }?.readBytes() }

    override fun create(path: String, bytes: ByteArray): String {
        ok(); if (failWrites) throw WriteFailed("no")
        check(!file(path).exists()) { "esiste già: $path" }
        file(path).parentFile!!.mkdirs()
        write(path, bytes, ByteArray(0))
        return path
    }

    override fun overwrite(path: String, bytes: ByteArray) {
        ok(); if (failWrites) throw WriteFailed("no")
        check(file(path).exists())
        write(path, bytes, file(path).readBytes())
    }

    private fun write(path: String, bytes: ByteArray, old: ByteArray) {
        written += path
        tear?.let { n ->
            tear = null
            // Come sul telefono: i primi byte nuovi sopra quelli vecchi, senza ancora il taglio.
            val part = bytes.copyOf(minOf(n, bytes.size))
            file(path).writeBytes(if (old.size > part.size) part + old.copyOfRange(part.size, old.size) else part)
            throw Off()
        }
        file(path).writeBytes(bytes)
    }

    override fun move(from: String, to: String): String {
        ok(); if (failWrites) throw WriteFailed("no")
        check(!file(to).exists()) { "esiste già: $to" }
        file(to).parentFile!!.mkdirs()
        check(file(from).renameTo(file(to)))
        return to
    }

    override fun delete(path: String) { ok(); file(path).delete() }
}

class MemoryIndex : Index {
    private val map = LinkedHashMap<Long, Rec>()
    private var next = 1L
    override fun all() = map.values.toList()
    override fun get(id: Long) = map[id]
    override fun put(rec: Rec): Long { val id = if (rec.id == 0L) next++ else rec.id; map[id] = rec.copy(id = id); return id }
    override fun remove(id: Long) { map.remove(id) }
}

class Bench {
    val root: File = Files.createTempDirectory("ortixnote").toFile()
    val disk = DiskFolder(root)
    val index = MemoryIndex()
    var now = 1_766_678_400_000L
    var engine = Engine(index) { now }.also { it.folder = disk }
    private var stamp = 1_700_000_000_000L

    /** Una modifica fatta da un altro programma. */
    fun outside(path: String, text: String) = outside(path, text.toByteArray())
    fun outside(path: String, bytes: ByteArray) {
        disk.file(path).parentFile!!.mkdirs()
        disk.file(path).writeBytes(bytes)
        stamp += 5000
        disk.file(path).setLastModified(stamp)
    }
    fun text(path: String) = disk.file(path).readText()
    fun files() = root.walkTopDown().filter { it.isFile }.map { it.relativeTo(root).path }.sorted().toList()
    fun id(path: String) = index.all().first { it.path == path }.id
    /** L'app muore e riparte: resta solo l'indice. */
    fun restart() { engine = Engine(index) { now }.also { it.folder = disk } }
    fun close() { root.deleteRecursively() }
}
