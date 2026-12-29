package com.omgodse.notally.room

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import it.ortix.note.core.Problem

/** La nota come appare negli elenchi: testo e voci sono solo l'inizio. Quella intera sta in [it.ortix.note.data.NoteFile]. */
@Entity(indices = [Index(value = ["folder", "pinned", "timestamp"])])
data class BaseNote(
    @PrimaryKey val id: Long,
    val type: Type,
    val folder: Folder,
    val color: Color,
    val title: String,
    val pinned: Boolean,
    val timestamp: Long,
    val labels: List<String>,
    val body: String,
    val items: List<ListItem>,
    /** Quante voci ha davvero la lista. */
    val count: Int,
    /** La sottocartella, vuota se la nota sta nella cartella scelta. */
    val place: String,
    val copies: Int,
    val problem: Problem,
) : Item
