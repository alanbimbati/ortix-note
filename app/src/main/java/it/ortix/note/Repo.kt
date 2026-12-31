package it.ortix.note

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.lifecycle.MutableLiveData
import com.omgodse.notally.R
import com.omgodse.notally.room.NotallyDatabase
import com.omgodse.notally.widget.WidgetProvider
import it.ortix.note.core.*
import it.ortix.note.data.RoomIndex
import it.ortix.note.sync.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow

/** Ciò che l'interfaccia deve far sapere sulla cartella. */
data class Status(
    val folder: String? = null,
    val readOnly: Boolean = false,
    val gone: Boolean = false,
    /** Note sparite tutte insieme: si chiede prima di toglierle. */
    val missing: Int = 0,
    /** Note non ancora scritte nella cartella. */
    val waiting: Int = 0,
    val conflicts: Int = 0,
)

/** L'unico punto da cui l'app legge e scrive le note. Vive quanto il processo, così un salvataggio non si interrompe con la schermata. */
object Repo {
    private lateinit var app: Application
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val prefs by lazy { app.getSharedPreferences("ortix", Context.MODE_PRIVATE) }
    private val index by lazy { RoomIndex(NotallyDatabase.getDatabase(app)) }
    private val saf get() = engine.folder as SafFolder?
    private val engine by lazy {
        Engine(index).apply {
            fallbackNote = app.getString(R.string.note)
            fallbackList = app.getString(R.string.list)
            readOnly = prefs.getBoolean(READ_ONLY, false)
            onWritable = { prefs.edit().putBoolean(READ_ONLY, false).apply() }
            folder = prefs.getString(FOLDER, null)?.let { SafFolder(app, Uri.parse(it)) }
        }
    }

    val status = MutableLiveData<Status>()
    /** Le note cambiate, da qui o da fuori. */
    val changes = MutableSharedFlow<Set<Long>>(extraBufferCapacity = 64)
    @Volatile private var gone = false
    @Volatile private var missing = 0

    // --- quando guardare la cartella ---

    private var visible = 0
    private var watching: Job? = null

    fun start(app: Application) {
        this.app = app
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { if (visible++ == 0) watch() }
            override fun onActivityStopped(activity: Activity) { if (--visible == 0) watching?.cancel() }
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /** SAF non avvisa dei cambiamenti: con l'app aperta si riguarda ogni pochi secondi, più di rado se la cartella è grande. */
    private fun watch() {
        watching?.cancel()
        watching = io.launch {
            while (isActive) {
                val from = System.nanoTime()
                scan()
                delay(((System.nanoTime() - from) / 1_000_000 * 20).coerceAtLeast(5_000))
            }
        }
    }

    suspend fun scan(acceptMissing: Boolean = false) = withContext(Dispatchers.IO) {
        attempt { engine.scan(acceptMissing).also { missing = it.missing; gone = false; announce(it.changed) } }
        if (gone && renew()) attempt { engine.scan(acceptMissing).also { missing = it.missing; gone = false; announce(it.changed) } }
        refresh()
    }

    /**
     * L'accesso alla cartella di Ortix va rinnovato chiedendo lo stato: si perde con un riavvio o quando Ortix
     * riassegna la cartella. Vero solo se Ortix ridà proprio la cartella in uso.
     */
    private fun renew(): Boolean {
        val f = saf?.takeIf { it.ortix } ?: return false
        return runCatching {
            val centro = it.ortix.centro.CentroOrtix(app)
            centro.contratto() > 0 && centro.stato().let { s -> s.uri == f.tree && centro.accesso(s)?.uri == f.tree }
        }.getOrDefault(false)
    }

    /** Un guasto della cartella non è mai un guasto dell'app: le modifiche aspettano nell'indice. */
    private inline fun attempt(block: () -> Unit) = try { block() } catch (_: FolderGone) { gone = true } catch (_: WriteFailed) {}

    private fun refresh() {
        val all = index.all()
        val now = Status(saf?.label, engine.readOnly, gone && engine.folder != null, missing, if (engine.folder == null) all.count { !it.purge } else all.count { it.dirty }, all.count { it.copies.isNotEmpty() && !it.trashed })
        if (now != status.value) status.postValue(now)
    }

    private fun announce(ids: Set<Long>) {
        if (ids.isEmpty()) return
        changes.tryEmit(ids)
        WidgetProvider.sendBroadcast(app, ids.toLongArray())
    }

    /** Dal database al file, senza far aspettare chi ha salvato. */
    private fun push(ids: Collection<Long>) = io.launch {
        for (id in ids) attempt { engine.push(id) }
        refresh()
        announce(ids.toSet())
    }

    // --- note ---

    suspend fun get(id: Long): Rec? = withContext(Dispatchers.IO) { index.get(id) }
    /** Per i widget, che sono già fuori dal thread principale. */
    fun getNow(id: Long): Rec? = index.get(id)

    suspend fun create(e: Edit, list: Boolean): Long = withContext(Dispatchers.IO) { engine.create(e, list).also { push(listOf(it)) } }
    suspend fun edit(id: Long, e: Edit, base: String?): Boolean = withContext(Dispatchers.IO) { engine.edit(id, e, base).also { if (it) push(listOf(id)) } }

    private fun each(ids: Collection<Long>, block: Engine.(Long) -> Unit) = io.launch {
        for (id in ids) engine.block(id)
        push(ids).join()
    }

    fun change(ids: Collection<Long>, e: Edit) = each(ids) { edit(it, e) }
    fun trash(ids: Collection<Long>) = each(ids) { trash(it) }
    fun restore(ids: Collection<Long>) = each(ids) { restore(it); edit(it, Edit(archived = false)) }
    fun purge(ids: Collection<Long>) = each(ids) { purge(it) }
    fun emptyTrash() = io.launch { attempt { engine.emptyTrash() }; refresh() }
    fun duplicate(ids: Collection<Long>) = io.launch { push(ids.mapNotNull(engine::duplicate)) }

    /** Dal widget: aspetta anche la scrittura del file, perché subito dopo il processo può essere chiuso. */
    suspend fun check(id: Long, at: Int, body: String, checked: Boolean) = withContext(Dispatchers.IO) {
        if (engine.check(id, at, body, checked)) push(listOf(id)).join() else announce(setOf(id))
    }

    /** Con [new] null l'etichetta si toglie. */
    fun relabel(old: String, new: String?) = io.launch {
        val ids = index.all().filter { old in MdDoc.parse(it.text).tags }.map { it.id }
        for (id in ids) index.get(id)?.let { r -> engine.edit(id, Edit(tags = MdDoc.parse(r.text).tags.mapNotNull { if (it == old) new else it }.distinct())) }
        push(ids)
    }

    // --- cartella ---

    val folderTree: Uri? get() = saf?.tree
    val folderLabel: String? get() = saf?.label
    /** Modifiche di note già nella cartella che non sono ancora arrivate sul disco. */
    val unwritten: Boolean get() = index.all().any { it.path != null && it.dirty }

    /**
     * Falso se la cartella non si può usare. Con [keepWritable] (dopo uno spostamento, se lì ci sono
     * solo le nostre note) resta com'era la possibilità di scrivere.
     */
    suspend fun choose(uri: Uri, keepWritable: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            app.contentResolver.takePersistableUriPermission(uri, flags)
            val f = SafFolder(app, uri)
            val same = uri == saf?.tree
            val full = if (same || keepWritable) engine.readOnly else f.hasContent()
            prefs.edit().putString(FOLDER, uri.toString()).putBoolean(READ_ONLY, full).commit()
            if (!same) engine.use(f, full)
        } catch (_: SecurityException) { return@withContext false } catch (_: FolderGone) { return@withContext false } catch (_: WriteFailed) { return@withContext false }
        for (p in app.contentResolver.persistedUriPermissions) if (p.uri != uri) runCatching { app.contentResolver.releasePersistableUriPermission(p.uri, flags) }
        missing = 0
        gone = false
        scan()
        main.launch { checkSyncthing() }
        true
    }

    fun allowWrites() = io.launch { engine.allowWrites(); scan() }

    /**
     * Porta le note rimaste solo nell'app nella cartella [uri], senza toccare i file che ci sono già. Ogni file
     * scritto viene riletto. Restituisce quante note non sono ancora arrivate, o null se la cartella non va.
     */
    suspend fun moveIn(uri: Uri): Int? = withContext(Dispatchers.IO) {
        val here = index.all().any { !it.purge && it.path == null }
        if (!choose(uri)) return@withContext null
        if (here) { engine.allowWrites(); scan() }
        index.all().count { it.dirty }
    }
    fun settleMissing(rewrite: Boolean) = io.launch { if (rewrite) { attempt { engine.rewriteMissing() }; scan() } else scan(true) }

    /** Per aprire con un'altra app un file che qui non si può mostrare. */
    suspend fun document(id: Long): Uri? = withContext(Dispatchers.IO) { index.get(id)?.path?.let { p -> runCatching { saf?.document(p) }.getOrNull() } }

    // --- copie in conflitto ---

    suspend fun versions(id: Long, copy: String) = withContext(Dispatchers.IO) { runCatching { engine.versions(id, copy) }.getOrNull() }
    suspend fun resolve(id: Long, copy: String, choice: Choice) = withContext(Dispatchers.IO) { attempt { engine.resolve(id, copy, choice) }; refresh(); announce(setOf(id)) }
    suspend fun merge(id: Long) = withContext(Dispatchers.IO) { attempt { engine.mergeCopies(id) }; refresh(); announce(setOf(id)) }

    // --- Syncthing ---

    private val key by lazy { SyncthingKey(app) }
    val syncthing = MutableLiveData<Pair<Signals, StView>>()
    val hasKey get() = key.saved
    val folderPath get() = saf?.path
    val folderUri get() = saf?.tree

    suspend fun checkSyncthing() = withContext(Dispatchers.IO) {
        val link = key.load()
        val f = saf ?: run { syncthing.postValue(Signals() to StView()); return@withContext }
        try {
            val s = f.signals()
            val view = Syncthing.check(s, f.path, if (link == null) emptyList() else f.recent(), link)
            if (f === saf) syncthing.postValue(s to view)
        } catch (_: FolderGone) { if (f === saf) syncthing.postValue(Signals() to StView(details = listOf(Msg(R.string.folder_gone_short)))) }
        catch (_: WriteFailed) { syncthing.postValue(Signals() to StView()) }
    }

    /** Conserva la chiave solo se Syncthing la accetta. Restituisce l'errore da mostrare. */
    suspend fun linkSyncthing(text: String, port: Int): Int? = withContext(Dispatchers.IO) {
        val clean = Syncthing.cleanKey(text) ?: return@withContext R.string.st_not_a_key
        try {
            key.save(StClient.link(port, clean))
            checkSyncthing()
            null
        } catch (_: WrongKey) { R.string.st_key_refused }
        catch (_: java.io.IOException) { R.string.st_unreachable }
        catch (_: java.security.GeneralSecurityException) { R.string.st_cannot_encrypt }
    }

    suspend fun forgetSyncthing() = withContext(Dispatchers.IO) { key.forget(); checkSyncthing() }
    suspend fun keyFromExport(uri: Uri): String? = withContext(Dispatchers.IO) { runCatching { app.contentResolver.openInputStream(uri)?.use(Syncthing::keyFromExport) }.getOrNull() }

    // --- bozze: per ritrovare una nota nuova se il sistema chiude l'app ---

    fun draft(token: String) = prefs.getLong("draft:$token", 0)
    fun saveDraft(token: String, id: Long?) = prefs.edit().apply { if (id == null) remove("draft:$token") else putLong("draft:$token", id) }.apply()

    private const val FOLDER = "folder"
    private const val READ_ONLY = "readOnly"
}
