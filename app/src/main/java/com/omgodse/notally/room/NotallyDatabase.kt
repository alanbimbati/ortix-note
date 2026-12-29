package com.omgodse.notally.room

import android.app.Application
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.sqlite.db.SupportSQLiteDatabase
import com.omgodse.notally.room.dao.BaseNoteDao
import com.omgodse.notally.room.dao.LabelDao
import it.ortix.note.data.NoteFile
import it.ortix.note.data.NoteFileDao
import it.ortix.note.data.NoteText

@TypeConverters(Converters::class)
@Database(entities = [BaseNote::class, Label::class, NoteFile::class, NoteText::class], version = 1)
abstract class NotallyDatabase : RoomDatabase() {

    abstract fun getLabelDao(): LabelDao
    abstract fun getBaseNoteDao(): BaseNoteDao
    abstract fun getNoteFileDao(): NoteFileDao

    companion object {

        const val DatabaseName = "OrtixNote"

        @Volatile
        private var instance: NotallyDatabase? = null

        fun getDatabase(app: Application): NotallyDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(app, NotallyDatabase::class.java, DatabaseName)
                    .addCallback(object : Callback() {
                        // Prima di toccare un file la sua copia qui dev'essere davvero su disco.
                        override fun onOpen(db: SupportSQLiteDatabase) = db.execSQL("PRAGMA synchronous=FULL")
                    })
                    .build().also { instance = it }
            }
        }
    }
}
