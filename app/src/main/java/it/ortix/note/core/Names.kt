package it.ortix.note.core

import java.text.Normalizer
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object Names {
    const val EXT = ".md"
    const val TRASH = ".trash/Ortix Note"
    /** Al posto dell'identificativo del dispositivo che Syncthing mette nelle sue copie. */
    private const val WE = "ORTIXNO"
    private const val MAX_BYTES = 180
    private val CONFLICT = Regex("""^(.+)\.sync-conflict-\d{8}-\d{6}(?:-[A-Z0-9]{7})?(\.[^.]+)?$""")
    private val RESERVED = Regex("(?i)^(con|prn|aux|nul|com\\d|lpt\\d)$")
    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    fun isNote(name: String) = name.endsWith(EXT, true) && !name.startsWith(".")
    fun name(path: String) = path.substringAfterLast('/')
    fun dir(path: String) = path.substringBeforeLast('/', "")
    fun stem(path: String) = name(path).let { if (it.endsWith(EXT, true)) it.dropLast(EXT.length) else it }
    fun join(dir: String, name: String) = if (dir.isEmpty()) name else "$dir/$name"
    fun inTrash(path: String) = path.startsWith("$TRASH/")

    /** Il percorso della nota di cui [path] è una copia in conflitto, o null. */
    fun original(path: String): String? = CONFLICT.matchEntire(name(path))?.let { join(dir(path), it.groupValues[1] + it.groupValues[2]) }

    fun conflict(path: String, now: Long): String =
        join(dir(path), stem(path) + ".sync-conflict-" + LocalDateTime.ofInstant(Instant.ofEpochMilli(now), ZoneId.systemDefault()).format(STAMP) + "-" + WE + EXT)

    /** Un nome valido su Android, Windows e nei link di Obsidian. */
    fun sanitize(title: String): String {
        var s = Normalizer.normalize(cut(title, 300), Normalizer.Form.NFC)
            .map { if (it.isISOControl() || it in "\\/:*?\"<>|#^[]" || it == '\u2028' || it == '\u2029') ' ' else it }.joinToString("")
            .replace(Regex(" {2,}"), " ").trim().trimStart('.', ' ').trimEnd('.', ' ')
        while (s.toByteArray().size > MAX_BYTES) s = s.dropLast(if (s.length > 1 && s.last().isLowSurrogate()) 2 else 1).trimEnd('.', ' ')
        if (RESERVED.matches(s) || CONFLICT.matches("$s$EXT")) s = "_$s".replace(".sync-conflict-", " sync-conflict-")
        return s
    }

    private fun cut(s: String, n: Int) = s.take(n).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }

    /** Il nome per una nota senza titolo: la prima riga, o [fallback] con la data. */
    fun derive(text: String, fallback: String, now: Long): String {
        val line = text.lineSequence().map { l -> (MdDoc.TASK.matchEntire(l)?.groupValues?.get(5) ?: l).trim().trimStart('#', '>', '-', '*', '+', ' ').replace(Regex("\\*\\*|__|~~|`"), "") }
            .firstOrNull { sanitize(it).isNotEmpty() }
        val words = line?.let(::sanitize)?.let { if (it.length <= 50) it else cut(it, 50).let { c -> c.substringBeforeLast(' ', c) } }?.let(::sanitize)
        return if (words.isNullOrEmpty()) fallback + " " + LocalDateTime.ofInstant(Instant.ofEpochMilli(now), ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm")) else words
    }

    /** La memoria di Android non distingue maiuscole e minuscole. */
    fun fold(path: String) = Normalizer.normalize(path, Normalizer.Form.NFC).lowercase()

    /** Aggiunge un numero finché il percorso non è libero. */
    fun unique(path: String, taken: (String) -> Boolean): String {
        if (!taken(path)) return path
        val stem = stem(path)
        return generateSequence(2) { it + 1 }.map { join(dir(path), "$stem $it$EXT") }.first { !taken(it) }
    }
}
