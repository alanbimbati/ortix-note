package it.ortix.note.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import com.omgodse.notally.room.BaseNote
import com.omgodse.notally.room.Color
import com.omgodse.notally.room.Folder
import com.omgodse.notally.room.Label
import com.omgodse.notally.room.ListItem
import com.omgodse.notally.room.NotallyDatabase
import com.omgodse.notally.room.Type
import it.ortix.note.core.Index
import it.ortix.note.core.MdDoc
import it.ortix.note.core.Names
import it.ortix.note.core.Problem
import it.ortix.note.core.Rec
import java.util.concurrent.ConcurrentHashMap

/** Un [Rec] nel database. */
@Entity
data class NoteFile(
    @PrimaryKey(autoGenerate = true) val id: Long,
    val path: String?,
    val target: String?,
    val raw: String,
    val pending: String?,
    val size: Long,
    val modified: Long,
    val touched: Boolean,
    val writing: Boolean,
    val purge: Boolean,
    val problem: Problem,
    val copies: List<String>,
) {
    constructor(r: Rec) : this(r.id, r.path, r.target, r.raw, r.pending, r.size, r.modified, r.touched, r.writing, r.purge, r.problem, r.copies)
    fun rec() = Rec(id, path, target, raw, pending, size, modified, touched, writing, purge, problem, copies)
}

/** Tutto il testo cercabile di una nota, in minuscolo. */
@Entity
class NoteText(@PrimaryKey val id: Long, val search: String)

@Dao
interface NoteFileDao {
    // Una riga alla volta: tutte insieme supererebbero la memoria di un cursore.
    @Query("SELECT id FROM NoteFile") fun ids(): List<Long>
    @Query("SELECT * FROM NoteFile WHERE id = :id") fun get(id: Long): NoteFile?
    @Insert fun insert(file: NoteFile): Long
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun replace(file: NoteFile)
    @Query("DELETE FROM NoteFile WHERE id = :id") fun delete(id: Long)
    @Upsert fun put(text: NoteText)
    @Query("DELETE FROM NoteText WHERE id = :id") fun deleteText(id: Long)
    @Insert(onConflict = OnConflictStrategy.IGNORE) fun labels(labels: List<Label>)
}

/** L'indice del motore: tiene in memoria le note e prepara le righe per gli elenchi. */
class RoomIndex(private val db: NotallyDatabase) : Index {
    private val files = db.getNoteFileDao()
    private val notes = db.getBaseNoteDao()
    private val cache by lazy { ConcurrentHashMap<Long, Rec>().also { m -> for (id in files.ids()) files.get(id)?.let { m[id] = it.rec() } } }

    override fun all() = cache.values.toList()
    override fun get(id: Long) = cache[id]

    override fun put(rec: Rec): Long {
        val old = cache[rec.id]
        var id = rec.id
        db.runInTransaction {
            if (id == 0L) id = files.insert(NoteFile(rec)) else files.replace(NoteFile(rec))
            if (rec.purge) { notes.delete(id); files.deleteText(id) }
            else if (old == null || old.text != rec.text || old.place != rec.place || old.copies != rec.copies || old.problem != rec.problem || old.modified != rec.modified) show(rec.copy(id = id))
        }
        cache[id] = rec.copy(id = id)
        return id
    }

    private fun show(rec: Rec) {
        val doc = MdDoc.parse(rec.text)
        val row = row(rec, doc)
        notes.put(row)
        files.put(NoteText(rec.id, (listOf(row.title, doc.text, row.place) + row.labels).joinToString("\n").lowercase()))
        if (row.labels.isNotEmpty() && row.folder != Folder.DELETED) files.labels(row.labels.map(::Label))
    }

    override fun remove(id: Long) {
        db.runInTransaction { files.delete(id); files.deleteText(id); notes.delete(id) }
        cache.remove(id)
    }

    override fun batch(block: () -> Unit) = db.runInTransaction(block)

    companion object {
        private const val EXCERPT = 1000
        private const val ITEMS = 10

        fun row(rec: Rec, doc: MdDoc = MdDoc.parse(rec.text)) = BaseNote(
            id = rec.id,
            type = if (doc.isList) Type.LIST else Type.NOTE,
            folder = if (rec.trashed) Folder.DELETED else if (doc.archived) Folder.ARCHIVED else Folder.NOTES,
            color = color(doc),
            title = doc.title(Names.stem(rec.place)),
            pinned = doc.pinned,
            timestamp = doc.date("created") ?: rec.modified,
            labels = doc.tags,
            body = if (doc.isList) "" else doc.text.take(EXCERPT),
            items = doc.tasks.take(ITEMS).map { ListItem(it.body, it.checked) },
            count = doc.tasks.size,
            place = Names.dir(rec.place.removePrefix(Names.TRASH + "/")),
            copies = if (rec.trashed) 0 else rec.copies.size,
            problem = rec.problem,
        )

        fun color(doc: MdDoc) = doc.color?.let { c -> Color.entries.firstOrNull { it.name.equals(c, true) } } ?: Color.DEFAULT
    }
}
