package it.ortix.centro

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * La cartella scelta con il selettore di Android, vista come [Trasloco.Albero]. Ogni guasto, anche
 * un permesso tolto, diventa [IOException]: chi chiama si ferma senza dedurre niente.
 */
class AlberoDocumenti(context: Context, val tree: Uri) : Trasloco.Albero {
    private val resolver = context.applicationContext.contentResolver
    private val root = DocumentsContract.getTreeDocumentId(tree)
    private val ids = HashMap<String, String>()
    /** Cartelle già elencate per intero: ciò che lì non ha un identificativo non c'è. */
    private val complete = HashSet<String>()

    private class Figlio(val id: String, val nome: String, val cartella: Boolean, val byte: Long)

    /** Il percorso vero, quando la cartella sta nella memoria del telefono o in una scheda SD. */
    val percorso: String? = if (tree.authority != "com.android.externalstorage.documents") null else {
        val volume = root.substringBefore(':')
        // La memoria interna di chi usa l'app: con un secondo utente non è /storage/emulated/0.
        @Suppress("DEPRECATION")
        val base = if (volume == "primary") Environment.getExternalStorageDirectory().path else "/storage/$volume"
        "$base/${root.substringAfter(':', "")}".trimEnd('/')
    }

    /** Spazio libero sul volume, o null se non si può sapere. */
    fun liberi(): Long? = percorso?.let { runCatching { StatFs(it).availableBytes }.getOrNull() }

    private fun uri(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    private fun <T> protetto(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("La cartella non è raggiungibile: ${e.message}", e)
    }

    private fun figli(id: String): List<Figlio> = protetto {
        val cursor = resolver.query(
            DocumentsContract.buildChildDocumentsUriUsingTree(tree, id),
            arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE),
            null, null, null
        ) ?: throw IOException("La cartella non risponde")
        cursor.use {
            val out = ArrayList<Figlio>()
            while (it.moveToNext()) {
                val name = it.getString(1) ?: continue
                out += Figlio(it.getString(0), name, it.getString(2) == Document.MIME_TYPE_DIR, it.getLong(3))
            }
            out
        }
    }

    override fun elenco(): Map<String, Long> {
        // Da Android 11 una cartella eliminata può risultare vuota: si controlla la radice.
        protetto {
            val alive = resolver.query(uri(root), arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)
                ?.use { it.moveToFirst() }
            if (alive != true) throw IOException("La cartella non è raggiungibile")
        }
        val out = LinkedHashMap<String, Long>()
        ids.clear()
        complete.clear()
        fun walk(id: String, prefix: String) {
            complete += prefix.trimEnd('/')
            for (child in figli(id)) {
                val path = prefix + child.nome
                ids[path] = child.id
                if (child.cartella) walk(child.id, "$path/") else out[path] = child.byte
            }
        }
        walk(root, "")
        return out
    }

    private fun id(path: String): String? {
        if (path.isEmpty()) return root
        ids[path]?.let { return it }
        val directory = path.substringBeforeLast('/', "")
        if (directory in complete) return null
        val parent = id(directory) ?: return null
        return figli(parent).firstOrNull { it.nome == path.substringAfterLast('/') }?.id?.also { ids[path] = it }
    }

    private fun esistente(path: String) = id(path) ?: throw IOException("«$path» non c'è più")

    override fun leggi(percorso: String): InputStream = protetto {
        resolver.openInputStream(uri(esistente(percorso))) ?: throw IOException("Non riesco a leggere «$percorso»")
    }

    private fun cartella(path: String): String {
        id(path)?.let { return it }
        val name = path.substringAfterLast('/')
        val made = DocumentsContract.createDocument(
            resolver, uri(cartella(path.substringBeforeLast('/', ""))), Document.MIME_TYPE_DIR, name
        ) ?: throw IOException("Non riesco a creare «$path»")
        complete += path
        return DocumentsContract.getDocumentId(made).also { ids[path] = it }
    }

    override fun crea(percorso: String): OutputStream = protetto {
        if (id(percorso) != null) throw IOException("«$percorso» c'è già")
        val parent = cartella(percorso.substringBeforeLast('/', ""))
        // Con un tipo generico Android non aggiunge un'estensione.
        val made = DocumentsContract.createDocument(
            resolver, uri(parent), "application/octet-stream", percorso.substringAfterLast('/')
        ) ?: throw IOException("Non riesco a creare «$percorso»")
        // Se il nome era stato preso nel frattempo, Android ne sceglie un altro.
        if (nome(made) != percorso.substringAfterLast('/')) {
            DocumentsContract.deleteDocument(resolver, made)
            throw IOException("«$percorso» c'è già")
        }
        ids[percorso] = DocumentsContract.getDocumentId(made)
        resolver.openOutputStream(made, "wt") ?: throw IOException("Non riesco a scrivere «$percorso»")
    }

    override fun rinomina(percorso: String, nome: String): Unit = protetto {
        val prefix = percorso.substring(0, percorso.lastIndexOf('/') + 1)
        if (id(prefix + nome) != null) throw IOException("«$nome» c'è già")
        val document = uri(esistente(percorso))
        // Null se l'identificativo non cambia; altrimenti è quello nuovo.
        val renamed = DocumentsContract.renameDocument(resolver, document, nome) ?: document
        ids.remove(percorso)
        if (nome(renamed) != nome) throw IOException("Android ha cambiato il nome di «$nome»")
        ids[prefix + nome] = DocumentsContract.getDocumentId(renamed)
    }

    private fun nome(document: Uri): String? =
        resolver.query(document, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }

    override fun elimina(percorso: String): Unit = protetto {
        require(percorso.substringAfterLast('/').startsWith(Trasloco.TEMPORANEO))
        id(percorso)?.let { DocumentsContract.deleteDocument(resolver, uri(it)) }
        ids.remove(percorso)
    }
}
