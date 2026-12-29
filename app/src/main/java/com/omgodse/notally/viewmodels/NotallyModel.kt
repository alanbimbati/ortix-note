package com.omgodse.notally.viewmodels

import android.app.Application
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import com.omgodse.notally.MarkerSpan
import com.omgodse.notally.R
import com.omgodse.notally.image.Event
import com.omgodse.notally.preferences.BetterLiveData
import com.omgodse.notally.preferences.Preferences
import com.omgodse.notally.room.Color
import com.omgodse.notally.room.Folder
import com.omgodse.notally.room.ListItem
import com.omgodse.notally.room.Type
import it.ortix.note.Repo
import it.ortix.note.core.Edit
import it.ortix.note.core.MdDoc
import it.ortix.note.core.Rec
import it.ortix.note.core.Task
import it.ortix.note.core.TooLong
import it.ortix.note.data.RoomIndex
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

class NotallyModel(private val app: Application) : AndroidViewModel(app) {

    val textSize = Preferences.getInstance(app).textSize.value

    var isNewNote = true
    var isFirstInstance = true

    var type = Type.NOTE

    /** 0 finché non c'è niente da salvare: una nota lasciata vuota non crea file. */
    var id = 0L
    var token = UUID.randomUUID().toString()
    var folder = Folder.NOTES
    val color = BetterLiveData(Color.DEFAULT)

    var title = String()
    val pinned = BetterLiveData(false)
    var timestamp = System.currentTimeMillis()

    val labels = BetterLiveData(ArrayList<String>())

    var body: Editable = SpannableStringBuilder()

    val items = ArrayList<ListItem>()

    val copies = BetterLiveData(0)

    /** La nota sullo schermo è stata cambiata da fuori. */
    val reloaded = MutableLiveData<Event<Unit>>()
    /** La nota non c'è più, o è diventata una lista (o viceversa): la schermata va chiusa o riaperta. */
    val left = MutableLiveData<Event<Type?>>()

    /** Il file da cui è partito ciò che si vede. */
    private var base: String? = null
    private var shown = Screen(String(), String(), emptyList(), emptyList(), Color.DEFAULT, false)
    private val mutex = Mutex()
    private var closed = false
    var leaving = false

    val searchBus = MutableLiveData<Event<Int>>()
    val searchEnabled = BetterLiveData(false)
    var query = String()
    private var lastQuery = String()
    val marker = MarkerSpan(0) // Temporary color, NotallyActivity will assign actual color


    fun closeSearch() {
        searchEnabled.value = false
        lastQuery = String()
        body.removeSpan(marker)
    }

    fun findNext() = find { body.indexOf(query, body.getSpanEnd(marker) + 1, ignoreCase = true).takeIf { it != -1 } ?: body.indexOf(query, ignoreCase = true) }

    fun findPrevious() = find { body.lastIndexOf(query, body.getSpanStart(marker) - 1, ignoreCase = true).takeIf { it != -1 } ?: body.lastIndexOf(query, ignoreCase = true) }

    private fun find(next: () -> Int) {
        if (query.isNotEmpty()) {
            if (query != lastQuery) {
                body.removeSpan(marker)
            }
            val start = next()
            if (start != -1) {
                val end = start + query.length
                body.setSpan(marker, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                searchBus.value = Event(end)
            } else {
                Toast.makeText(app, R.string.no_results, Toast.LENGTH_SHORT).show()
            }
            lastQuery = query
        }
    }


    fun togglePin() {
        pinned.value = !pinned.value
    }


    /** Ciò che si vede, per capire che cosa è cambiato e se è cambiato ancora mentre si salvava. */
    private data class Screen(val title: String, val text: String, val tasks: List<Task>, val labels: List<String>, val color: Color, val pinned: Boolean)

    private fun kept() = items.filter { item -> item.src >= 0 || item.body.isNotBlank() }

    private fun screen(kept: List<ListItem> = kept()) = Screen(
        title.trim(), body.toString().trim('\n'), kept.map { Task(it.body.trim(), it.checked, it.src) }, ArrayList(labels.value), color.value, pinned.value
    )

    fun isEmpty() = title.isBlank() && body.isBlank() && items.none { item -> item.body.isNotBlank() }

    suspend fun setState(id: Long) {
        val rec = if (id != 0L) Repo.get(id) else null
        if (rec != null) {
            isNewNote = false
            this.id = id
            show(rec)
            val doc = MdDoc.parse(rec.text)
            if (doc.isList != (type == Type.LIST)) { closed = true; left.value = Event(if (doc.isList) Type.LIST else Type.NOTE) }
        } else if (id != 0L) {
            Toast.makeText(app, R.string.cant_find_note, Toast.LENGTH_LONG).show()
        }
    }

    private fun show(rec: Rec) {
        val doc = MdDoc.parse(rec.text)
        val row = RoomIndex.row(rec, doc)
        base = rec.text
        folder = row.folder
        color.value = row.color
        title = row.title
        pinned.value = row.pinned
        timestamp = row.timestamp
        labels.value = ArrayList(row.labels)
        copies.value = row.copies
        if (type == Type.NOTE) replaceBody(doc.text)
        items.clear()
        doc.tasks.mapTo(items) { ListItem(it.body, it.checked, it.src) }
        shown = screen()
    }

    /** Cambia solo il tratto diverso, così il cursore resta dov'era. */
    private fun replaceBody(new: String) {
        val old = body.toString()
        val start = old.commonPrefixWith(new).length
        val end = old.substring(start).commonSuffixWith(new.substring(start)).length
        body.replace(start, old.length - end, new, start, new.length - end)
    }


    /** Porta la modifica nel database, e da lì nel file. Se la nota è cambiata fuori, qui torna la versione unita. */
    suspend fun saveNote() = mutex.withLock {
        if (closed) return@withLock
        val sent = kept()
        val now = screen(sent)
        try {
            if (id == 0L) {
                if (isEmpty()) return@withLock
                val edit = Edit(now.title, now.text.takeIf { type == Type.NOTE }, now.tasks.takeIf { type == Type.LIST }, now.labels, now.color.name.lowercase(), now.pinned)
                id = Repo.create(edit, type == Type.LIST)
                if (!leaving) Repo.saveDraft(token, id)
            } else if (now != shown) {
                val edit = Edit(
                    now.title.takeIf { it != shown.title },
                    now.text.takeIf { type == Type.NOTE && it != shown.text },
                    now.tasks.takeIf { type == Type.LIST && it != shown.tasks },
                    now.labels.takeIf { it != shown.labels },
                    now.color.name.lowercase().takeIf { now.color != shown.color },
                    now.pinned.takeIf { it != shown.pinned },
                )
                Repo.edit(id, edit, base)
            }
        } catch (_: TooLong) {
            Toast.makeText(app, R.string.too_long, Toast.LENGTH_LONG).show()
            return@withLock
        }
        val rec = Repo.get(id)
        if (rec == null) {
            // Eliminata fuori. Se qui c'era qualcosa di nuovo, il testo si salva come nota nuova.
            if (now == shown) { closed = true; left.value = Event(null) } else { id = 0; base = null; items.forEach { it.src = -1 } }
            return@withLock
        }
        settle(rec, sent, now)
    }

    private fun settle(rec: Rec, sent: List<ListItem>, now: Screen) {
        copies.value = rec.copies.size
        if (rec.text == base && now == shown) return
        val doc = MdDoc.parse(rec.text)
        val row = RoomIndex.row(rec, doc)
        val body = if (type == Type.NOTE) doc.text == now.text else doc.tasks.map { it.body to it.checked } == now.tasks.map { it.body to it.checked }
        if (body && row.labels == now.labels && row.color == now.color && row.pinned == now.pinned) {
            // Nel file c'è ciò che si vede: si riparte da qui.
            base = rec.text
            sent.forEachIndexed { index, item -> item.src = doc.tasks.getOrNull(index)?.src ?: -1 }
            shown = now.copy(tasks = if (type == Type.LIST) now.tasks.mapIndexed { index, task -> task.copy(src = doc.tasks[index].src) } else now.tasks)
            return
        }
        // Qualcuno ha scritto intanto. Se anche qui si è continuato a scrivere, ci pensa il prossimo salvataggio.
        if (screen() != now) return
        if (type != row.type && (type == Type.LIST || row.count > 0)) { closed = true; left.value = Event(row.type); return }
        show(rec)
        reloaded.value = Event(Unit)
    }

    /** Dopo un'azione che porta via la nota non si salva più. */
    suspend fun leave(action: (Long) -> Unit) {
        saveNote()
        mutex.withLock { closed = true }
        if (id != 0L) action(id)
    }
}
