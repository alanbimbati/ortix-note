package it.ortix.note.sync

import android.content.Context
import android.net.Uri
import android.os.Environment
import com.omgodse.notally.R
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import it.ortix.note.core.Entry
import it.ortix.note.core.FolderGone
import it.ortix.note.core.Names
import it.ortix.note.core.NoteFolder
import it.ortix.note.core.WriteFailed
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.nio.ByteBuffer

/** La cartella scelta dall'utente, attraverso lo Storage Access Framework. */
class SafFolder(context: Context, val tree: Uri) : NoteFolder {
    private companion object {
        const val ORTIX_DOCUMENTS = "it.ortix.file.cartelle"
    }

    private val resolver = context.contentResolver
    private val ortixLabel = context.getString(R.string.ortix_folder_label)
    private val rootId = DocumentsContract.getTreeDocumentId(tree)
    private val ids = java.util.concurrent.ConcurrentHashMap<String, String>()

    private class Child(val id: String, val name: String, val dir: Boolean, val size: Long, val modified: Long)

    private fun uri(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: FolderGone) { throw e }
    catch (e: WriteFailed) { throw e }
    catch (e: SecurityException) { throw FolderGone("Permesso alla cartella revocato", e) }
    catch (e: Exception) {
        // Un singolo file che non si scrive è diverso da una cartella che non c'è più.
        if (alive()) throw WriteFailed("Operazione non riuscita: ${e.message}", e) else throw FolderGone("La cartella non è raggiungibile", e)
    }

    private val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)

    private fun query(u: Uri): List<Child> = resolver.query(u, columns, null, null, null)?.use { c ->
        buildList { while (c.moveToNext()) c.getString(1)?.let { add(Child(c.getString(0), it, c.getString(2) == Document.MIME_TYPE_DIR, c.getLong(3), c.getLong(4))) } }
    } ?: throw FolderGone("La cartella non risponde")

    private fun children(id: String) = query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id))

    // Da Android 11 una cartella eliminata può risultare vuota invece di dare errore: si controlla la radice.
    private fun alive() = runCatching { query(uri(rootId)).isNotEmpty() }.getOrDefault(false)

    override fun list(): List<Entry> = guarded {
        if (!alive()) throw FolderGone("La cartella non è raggiungibile")
        val out = ArrayList<Entry>()
        val found = HashMap<String, String>()
        fun walk(id: String, dir: String) {
            for (c in children(id)) {
                val path = Names.join(dir, c.name)
                if (c.dir) {
                    val ours = Names.TRASH == path || Names.TRASH.startsWith("$path/")
                    if (c.name.startsWith(".") && !ours) continue
                    found[path] = c.id
                    // Di .trash interessa solo la nostra parte.
                    if (Names.TRASH.startsWith("$path/")) children(c.id).firstOrNull { it.dir && Names.join(path, it.name) == Names.TRASH }?.let { found[Names.TRASH] = it.id; walk(it.id, Names.TRASH) }
                    else walk(c.id, path)
                } else if (Names.isNote(c.name)) {
                    found[path] = c.id
                    out += Entry(path, c.size, c.modified)
                }
            }
        }
        walk(rootId, "")
        ids.clear(); ids.putAll(found)
        out
    }

    /** Vero se la cartella scelta contiene già qualcosa di visibile. */
    fun hasContent() = guarded { children(rootId).any { !it.name.startsWith(".") } }

    private fun find(path: String): Child? {
        ids[path]?.let { id -> runCatching { query(uri(id)).firstOrNull() }.getOrNull()?.let { if (it.name == Names.name(path)) return it } }
        ids.remove(path)
        val dir = Names.dir(path)
        val parent = if (dir.isEmpty()) rootId else find(dir)?.takeIf { it.dir }?.id ?: return null
        return children(parent).firstOrNull { Names.fold(it.name) == Names.fold(Names.name(path)) }?.also { ids[path] = it.id }
    }

    private fun dirId(path: String): String {
        if (path.isEmpty()) return rootId
        find(path)?.takeIf { it.dir }?.let { return it.id }
        val made = DocumentsContract.createDocument(resolver, uri(dirId(Names.dir(path))), Document.MIME_TYPE_DIR, Names.name(path)) ?: throw WriteFailed("Impossibile creare $path")
        return DocumentsContract.getDocumentId(made).also { ids[path] = it }
    }

    private fun nameOf(u: Uri) = query(u).first().name

    override fun stat(path: String): Entry? = guarded { find(path)?.takeIf { !it.dir }?.let { Entry(path, it.size, it.modified) } ?: run { if (!alive()) throw FolderGone("La cartella non è raggiungibile"); null } }

    override fun read(path: String): ByteArray? = guarded {
        val f = find(path) ?: run { if (!alive()) throw FolderGone("La cartella non è raggiungibile"); return null }
        try { resolver.openInputStream(uri(f.id))?.use { it.readBytes() } } catch (_: FileNotFoundException) { if (!alive()) throw FolderGone("La cartella non è raggiungibile"); null }
    }

    override fun create(path: String, bytes: ByteArray): String = guarded {
        if (!alive()) throw FolderGone("La cartella non è raggiungibile")
        val dir = Names.dir(path)
        // Con un tipo generico Android non aggiunge una seconda estensione.
        val u = DocumentsContract.createDocument(resolver, uri(dirId(dir)), "application/octet-stream", Names.name(path)) ?: throw WriteFailed("Impossibile creare $path")
        val made = Names.join(dir, nameOf(u))
        ids[made] = DocumentsContract.getDocumentId(u)
        write(u, bytes)
        made
    }

    override fun overwrite(path: String, bytes: ByteArray) = guarded { write(uri((find(path) ?: throw WriteFailed("Manca $path")).id), bytes) }

    /** Prima i byte nuovi, poi il taglio alla lunghezza giusta: il file non resta mai vuoto. */
    private fun write(u: Uri, bytes: ByteArray) {
        val fd = resolver.openFileDescriptor(u, "rw") ?: throw WriteFailed("Impossibile aprire il file")
        fd.use {
            FileOutputStream(it.fileDescriptor).use { out ->
                val b = ByteBuffer.wrap(bytes)
                while (b.hasRemaining()) out.channel.write(b)
                out.channel.truncate(bytes.size.toLong())
                runCatching { out.channel.force(true) }
            }
        }
    }

    override fun move(from: String, to: String): String = guarded {
        val f = find(from) ?: throw WriteFailed("Manca $from")
        var u = uri(f.id)
        var dir = Names.dir(from)
        val goal = Names.dir(to)
        val name = Names.name(to)
        if (dir != goal) {
            val target = dirId(goal)
            // Se nella destinazione c'è già quel nome si rinomina prima, con un nome che nessuno usa.
            if (find(Names.join(goal, f.name)) != null) {
                val step = Names.stem(name) + " " + System.nanoTime().toString(36) + Names.EXT
                u = DocumentsContract.renameDocument(resolver, u, step) ?: throw WriteFailed("Impossibile rinominare $from")
            }
            u = if (tree.authority == ORTIX_DOCUMENTS) copyThenDelete(u, uri(target), from)
            else DocumentsContract.moveDocument(resolver, u, uri(if (dir.isEmpty()) rootId else find(dir)!!.id), uri(target)) ?: throw WriteFailed("Impossibile spostare $from")
            dir = goal
        }
        if (nameOf(u) != name) u = DocumentsContract.renameDocument(resolver, u, name) ?: u
        ids.remove(from)
        Names.join(dir, nameOf(u)).also { ids[it] = DocumentsContract.getDocumentId(u) }
    }

    /** Le cartelle di Ortix non sanno spostare: si copia, si rilegge e solo allora si toglie l'originale. */
    private fun copyThenDelete(source: Uri, parent: Uri, from: String): Uri {
        val bytes = resolver.openInputStream(source)?.use { it.readBytes() } ?: throw WriteFailed("Impossibile leggere $from")
        val copy = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", nameOf(source))
            ?: throw WriteFailed("Impossibile spostare $from")
        write(copy, bytes)
        if (resolver.openInputStream(copy)?.use { it.readBytes() }?.contentEquals(bytes) != true) throw WriteFailed("Copia non riuscita: $from")
        DocumentsContract.deleteDocument(resolver, source)
        return copy
    }

    override fun delete(path: String) = guarded {
        find(path)?.let { try { DocumentsContract.deleteDocument(resolver, uri(it.id)) } catch (_: FileNotFoundException) {} }
        ids.remove(path)
        Unit
    }

    fun document(path: String): Uri? = guarded { find(path)?.let { uri(it.id) } }

    // --- Syncthing ---

    /** Il percorso vero, quando la cartella sta nella memoria del telefono o in una scheda SD. */
    val path: String? = if (tree.authority != "com.android.externalstorage.documents") null else "${top()}/${rootId.substringAfter(':', "")}".trimEnd('/')

    @Suppress("DEPRECATION")
    private fun top() = rootId.substringBefore(':').let { if (it == "primary") Environment.getExternalStorageDirectory().path else "/storage/$it" }

    val ortix: Boolean get() = tree.authority == ORTIX_DOCUMENTS

    val label: String get() = if (tree.authority == ORTIX_DOCUMENTS) ortixLabel else rootId.substringAfter(':').ifEmpty { rootId }

    /** Le cartelle superiori sono fuori dal permesso: si guarda solo se il segnale esiste, quando Android lo dice. */
    fun signals(): Signals = guarded {
        val root = children(rootId)
        val marker = root.firstOrNull { it.name == Signals.MARKER }
        var incoming = root.count { Signals.incoming(it.name) }
        for ((p, id) in ids.toMap()) if (!p.endsWith(Names.EXT, true) && !p.startsWith(".")) incoming += runCatching { children(id).count { Signals.incoming(it.name) } }.getOrDefault(0)
        Signals(
            marker = when {
                marker != null -> Marker(if (marker.dir) runCatching { folderId(marker.id) }.getOrNull() else null)
                path != null && Signals.above(File(path), File(top())) -> Marker(null, above = true)
                else -> null
            },
            versions = root.any { it.name == Signals.VERSIONS },
            incoming = incoming,
        )
    }

    private fun folderId(markerId: String): String? = children(markerId)
        .filter { !it.dir && it.name.startsWith("syncthing-folder-") && it.size <= 4096 }
        .firstNotNullOfOrNull { f -> resolver.openInputStream(uri(f.id))?.use { it.readBytes() }?.let { Signals.folderId(String(it)) } }

    /** I file cambiati per ultimi: dicono se Syncthing ha già visto le modifiche più nuove. */
    fun recent(): List<Recent> = list().filter { !Names.inTrash(it.path) && Names.original(it.path) == null }
        .sortedByDescending { it.modified }.take(3).map { e -> Recent(e.path, e.size, e.modified) { read(e.path) } }
}
