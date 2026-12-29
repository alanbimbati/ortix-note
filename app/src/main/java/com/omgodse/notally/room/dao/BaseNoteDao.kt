package com.omgodse.notally.room.dao

import androidx.lifecycle.LiveData
import androidx.lifecycle.Transformations
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.omgodse.notally.room.BaseNote
import com.omgodse.notally.room.Folder

/** Sola lettura per l'interfaccia: a scrivere è [it.ortix.note.data.RoomIndex]. */
@Dao
interface BaseNoteDao {

    @Upsert
    fun put(baseNote: BaseNote)

    @Query("DELETE FROM BaseNote WHERE id = :id")
    fun delete(id: Long)


    @Query("SELECT * FROM BaseNote WHERE folder = :folder ORDER BY pinned DESC, timestamp DESC")
    fun getFrom(folder: Folder): LiveData<List<BaseNote>>

    @Query("SELECT * FROM BaseNote WHERE folder = 'NOTES' AND problem = 'NONE' ORDER BY pinned DESC, timestamp DESC")
    suspend fun getAllNotes(): List<BaseNote>

    @Query("SELECT * FROM BaseNote WHERE copies > 0 ORDER BY title")
    fun getConflicts(): LiveData<List<BaseNote>>


    /** The labels are a JSON array, so they are filtered here. */
    fun getBaseNotesByLabel(label: String): LiveData<List<BaseNote>> {
        val result = getWithLabels(Folder.NOTES)
        return Transformations.map(result) { list -> list.filter { baseNote -> baseNote.labels.contains(label) } }
    }

    @Query("SELECT * FROM BaseNote WHERE folder = :folder AND labels != '[]' ORDER BY pinned DESC, timestamp DESC")
    fun getWithLabels(folder: Folder): LiveData<List<BaseNote>>


    /** [keyword] in minuscolo, come [it.ortix.note.data.NoteText.search]. */
    @Query("SELECT BaseNote.* FROM BaseNote JOIN NoteText USING (id) WHERE folder = :folder AND instr(search, :keyword) > 0 ORDER BY pinned DESC, timestamp DESC")
    fun getBaseNotesByKeyword(keyword: String, folder: Folder): LiveData<List<BaseNote>>
}
