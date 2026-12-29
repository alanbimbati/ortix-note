package com.omgodse.notally.room

/** [src] è la riga di partenza nel file, -1 per una voce nuova. */
data class ListItem(var body: String, var checked: Boolean, var src: Int = -1)
