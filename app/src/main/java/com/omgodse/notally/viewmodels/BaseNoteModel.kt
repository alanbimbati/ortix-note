package com.omgodse.notally.viewmodels

import android.app.Application
import android.net.Uri
import android.print.PostPDFGenerator
import android.text.Html
import android.widget.Toast
import androidx.core.text.toHtml
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Transformations
import androidx.lifecycle.viewModelScope
import com.omgodse.notally.ActionMode
import com.omgodse.notally.R
import com.omgodse.notally.miscellaneous.Operations
import com.omgodse.notally.preferences.BetterLiveData
import com.omgodse.notally.preferences.ListInfo
import com.omgodse.notally.preferences.Preferences
import com.omgodse.notally.preferences.SeekbarInfo
import com.omgodse.notally.room.BaseNote
import com.omgodse.notally.room.Color
import com.omgodse.notally.room.Folder
import com.omgodse.notally.room.Header
import com.omgodse.notally.room.Item
import com.omgodse.notally.room.Label
import com.omgodse.notally.room.ListItem
import com.omgodse.notally.room.NotallyDatabase
import com.omgodse.notally.room.livedata.Content
import it.ortix.note.Repo
import it.ortix.note.core.Edit
import it.ortix.note.core.MdDoc
import it.ortix.note.core.Names
import it.ortix.note.ui.Markdown
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.DateFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BaseNoteModel(private val app: Application) : AndroidViewModel(app) {

    private val database = NotallyDatabase.getDatabase(app)
    private val labelDao = database.getLabelDao()
    private val baseNoteDao = database.getBaseNoteDao()

    private val labelCache = HashMap<String, Content>()

    var currentFile: File? = null

    val labels = labelDao.getAll()
    val baseNotes = Content(baseNoteDao.getFrom(Folder.NOTES), ::transform)
    val deletedNotes = Content(baseNoteDao.getFrom(Folder.DELETED), ::transform)
    val archivedNotes = Content(baseNoteDao.getFrom(Folder.ARCHIVED), ::transform)

    val searchQuery = BetterLiveData(Pair(String(), Folder.NOTES))
    val searchResults = Transformations.switchMap(searchQuery) { (keyword, folder) ->
        if (keyword.isEmpty()) {
            MutableLiveData(emptyList())
        } else {
            Transformations.map(baseNoteDao.getBaseNotesByKeyword(keyword.lowercase(), folder), ::transform)
        }
    }

    private val pinned = Header(app.getString(R.string.pinned))
    private val others = Header(app.getString(R.string.others))

    val preferences = Preferences.getInstance(app)

    val actionMode = ActionMode()

    fun getNotesByLabel(label: String): Content {
        if (labelCache[label] == null) {
            labelCache[label] = Content(baseNoteDao.getBaseNotesByLabel(label), ::transform)
        }
        return requireNotNull(labelCache[label])
    }


    fun updateSearchKeyword(keyword: String) {
        val current = searchQuery.value.first
        if (current != keyword) {
            searchQuery.value = Pair(keyword, searchQuery.value.second)
        }
    }

    fun updateSearchFolder(folder: Folder) {
        val current = searchQuery.value.second
        if (current != folder) {
            searchQuery.value = Pair(searchQuery.value.first, folder)
        }
    }


    private fun transform(list: List<BaseNote>) = transform(list, pinned, others)


    fun savePreference(info: SeekbarInfo, value: Int) = executeAsync { preferences.savePreference(info, value) }

    fun savePreference(info: ListInfo, value: String) = executeAsync { preferences.savePreference(info, value) }


    fun writeCurrentFileToUri(uri: Uri) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val output = app.contentResolver.openOutputStream(uri) as FileOutputStream
                output.channel.truncate(0)
                val input = FileInputStream(requireNotNull(currentFile))
                input.copyTo(output)
                input.close()
                output.close()
            }
            Toast.makeText(app, R.string.saved_to_device, Toast.LENGTH_LONG).show()
        }
    }


    /** Gli elenchi hanno solo l'inizio del testo: qui serve la nota intera. */
    class Full(val title: String, val timestamp: Long, val list: Boolean, val text: String, val items: List<ListItem>, val raw: String)

    suspend fun getFull(baseNote: BaseNote): Full? {
        val rec = Repo.get(baseNote.id) ?: return null
        val doc = MdDoc.parse(rec.text)
        return Full(baseNote.title, baseNote.timestamp, doc.isList, doc.text, doc.tasks.map { ListItem(it.body, it.checked) }, rec.text)
    }

    private fun file(note: Full, extension: String) = File(getExportedPath(), Names.sanitize(note.title).ifEmpty { app.getString(R.string.note) } + "." + extension)

    suspend fun getMDFile(note: Full) = withContext(Dispatchers.IO) { file(note, "md").also { it.writeText(note.raw) } }

    suspend fun getTXTFile(note: Full) = withContext(Dispatchers.IO) {
        val file = file(note, "txt")
        file.bufferedWriter().use { writer ->
            if (note.title.isNotEmpty()) {
                writer.append("${note.title}\n\n")
            }
            if (preferences.showDateCreated()) {
                writer.append("${DateFormat.getDateInstance(DateFormat.FULL).format(note.timestamp)}\n\n")
            }
            writer.append(if (note.list) Operations.getBody(note.items) else note.text)
        }
        file
    }

    suspend fun getHTMLFile(note: Full) = withContext(Dispatchers.IO) { file(note, "html").also { it.writeText(getHTML(note, preferences.showDateCreated())) } }

    fun getPDFFile(note: Full, onResult: PostPDFGenerator.OnResult) {
        PostPDFGenerator.create(file(note, "pdf"), getHTML(note, preferences.showDateCreated()), app, onResult)
    }


    private fun selected(notify: Boolean): List<Long> {
        val ids = actionMode.selectedIds.toList()
        actionMode.close(notify)
        return ids
    }

    fun pinBaseNote(pinned: Boolean) { Repo.change(selected(false), Edit(pinned = pinned)) }

    fun colorBaseNote(color: Color) { Repo.change(selected(true), Edit(color = color.name.lowercase())) }

    fun copyBaseNote() { Repo.duplicate(selected(true)) }

    fun moveBaseNotes(folder: Folder) {
        val ids = selected(false)
        when (folder) {
            Folder.NOTES -> Repo.restore(ids)
            Folder.DELETED -> Repo.trash(ids)
            Folder.ARCHIVED -> Repo.change(ids, Edit(archived = true))
        }
    }

    fun updateBaseNoteLabels(labels: List<String>, id: Long) {
        actionMode.close(true)
        Repo.change(listOf(id), Edit(tags = labels))
    }

    fun deleteBaseNotes() { Repo.purge(selected(false)) }

    fun deleteAllBaseNotes() { Repo.emptyTrash() }


    suspend fun getAllLabels() = withContext(Dispatchers.IO) { labelDao.getArrayOfAll() }

    fun deleteLabel(value: String) = executeAsync { labelDao.delete(value); Repo.relabel(value, null) }

    fun insertLabel(label: Label, onComplete: (success: Boolean) -> Unit) =
        executeAsyncWithCallback({ labelDao.insert(label) }, onComplete)

    fun updateLabel(oldValue: String, newValue: String, onComplete: (success: Boolean) -> Unit) =
        executeAsyncWithCallback({ labelDao.update(oldValue, newValue); Repo.relabel(oldValue, newValue) }, onComplete)


    private fun getEmptyFolder(name: String): File {
        val folder = File(app.cacheDir, name)
        if (folder.exists()) {
            clear(folder)
        } else folder.mkdir()
        return folder
    }

    private fun clear(directory: File) {
        val files = directory.listFiles()
        if (files != null) {
            for (file in files) {
                file.delete()
            }
        }
    }

    private fun getExportedPath() = getEmptyFolder("exported")


    private fun getHTML(note: Full, showDateCreated: Boolean) = buildString {
        val date = DateFormat.getDateInstance(DateFormat.FULL).format(note.timestamp)
        val title = Html.escapeHtml(note.title)

        append("<!DOCTYPE html>")
        append("<html><head>")
        append("<meta charset=\"UTF-8\"><title>$title</title>")
        append("<style>h1{letter-spacing:0.5px}body{letter-spacing:0.25px;line-height:1.3}</style>")
        append("</head><body>")
        append("<h2>$title</h2>")

        if (showDateCreated) {
            append("<p>$date</p>")
        }

        if (note.list) {
            append("<ol style=\"list-style: none; padding: 0;\">")
            note.items.forEach { item ->
                val body = Html.escapeHtml(item.body)
                val checked = if (item.checked) "checked" else ""
                append("<li><input style=\"margin-right:8px;\" type=\"checkbox\" $checked>$body</li>")
            }
            append("</ol>")
        } else append(Markdown.plain(note.text).toHtml())
        append("</body></html>")
    }


    private fun executeAsync(function: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) { function() }
    }

    companion object {

        fun transform(list: List<BaseNote>, pinned: Header, others: Header): List<Item> {
            if (list.isEmpty()) {
                return list
            } else {
                val firstNote = list[0]
                return if (firstNote.pinned) {
                    val newList = ArrayList<Item>(list.size + 2)
                    newList.add(pinned)

                    val firstUnpinnedNote = list.indexOfFirst { baseNote -> !baseNote.pinned }
                    list.forEachIndexed { index, baseNote ->
                        if (index == firstUnpinnedNote) {
                            newList.add(others)
                        }
                        newList.add(baseNote)
                    }
                    newList
                } else list
            }
        }
    }
}