package it.ortix.note.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Toast
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.omgodse.notally.R
import it.ortix.centro.AlberoDocumenti
import it.ortix.centro.CentroOrtix
import it.ortix.centro.Trasloco
import it.ortix.note.Repo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Sposta le note in un'altra cartella: anteprima, copia verificata, poi il cambio solo se confermato.
 * La cartella di prima non viene toccata. La destinazione scelta resta annotata: dopo
 * un'interruzione si riprende, e ciò che è già arrivato non si ricopia.
 */
class MoveFolder : AppCompatActivity() {
    private val prefs by lazy { getSharedPreferences("trasloco", Context.MODE_PRIVATE) }
    private val centro by lazy { CentroOrtix(this) }
    private lateinit var page: LinearLayout
    private var working: Job? = null

    private var ortix: CentroOrtix.Stato? = null
    private var finished: Preview? = null

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) preview(uri)
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        // Da Android 15 la pagina arriva fin sotto le barre: si lascia il loro spazio.
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(page) })
    }

    /** All'avvio e al ritorno da Ortix o dal selettore si rilegge la proposta. */
    override fun onResume() {
        super.onResume()
        if (working?.isActive == true || page.tag == PREVIEW) return
        lifecycleScope.launch {
            ortix = withContext(Dispatchers.IO) { centro.stato().takeIf { it.disponibile } }
            // Al ritorno da Ortix la pagina finale dice com'è adesso.
            val moved = finished
            if (moved != null) done(moved) else if (page.tag != PREVIEW) start()
        }
    }

    private fun text(value: CharSequence) = page.addView(TextView(this).apply {
        text = value
        setTextAppearance(android.R.style.TextAppearance_Material_Body1)
        setPadding(0, 0, 0, (12 * resources.displayMetrics.density).toInt())
    })

    private fun button(label: Int, run: () -> Unit): Button = Button(this).apply {
        setText(label)
        setOnClickListener { run() }
    }.also { page.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { gravity = Gravity.CENTER }) }

    private fun clear(tag: Any? = null) {
        page.removeAllViews()
        page.tag = tag
        // Il tema dell'app non ha la barra: il titolo sta nella pagina.
        text(getString(R.string.move_title))
    }

    private fun start(message: String? = null) {
        clear()
        message?.let(::text)
        val from = Repo.folderLabel ?: return run { text(getString(R.string.no_folder)) }
        text(getString(R.string.move_intro, from))
        val proposed = ortix
        if (proposed != null) {
            // Se Ortix indica la cartella già in uso non c'è niente da proporre.
            if (proposed.assegnata) { if (!short(proposed.percorso!!).equals(from, true)) text(getString(R.string.move_ortix_folder, short(proposed.percorso!!))) }
            else button(R.string.move_ask_ortix) { asked(centro.richiediCartella(this)) }
        }
        val pending = prefs.getString(DESTINATION, null)
        if (pending != null) {
            text(getString(R.string.move_pending, short(Uri.parse(pending).lastPathSegment.orEmpty())))
            button(R.string.move_resume) { preview(Uri.parse(pending)) }
        }
        button(R.string.move_choose) {
            // La scelta di Android parte dalla cartella proposta da Ortix, se c'è; si può cambiare lì.
            val initial = proposed?.takeIf { it.assegnata }?.let { centro.scelta(it) }
                ?.getParcelableExtra<Uri>(android.provider.DocumentsContract.EXTRA_INITIAL_URI)
            picker.launch(initial)
        }
    }

    private fun short(path: String) = path.replace(Regex("^/storage/emulated/\\d+/"), "").substringAfter(':')

    private class Preview(
        val from: AlberoDocumenti, val to: AlberoDocumenti, val plan: Trasloco.Piano, val free: Long?
    )

    private fun preview(uri: Uri) {
        clear(PREVIEW)
        text(getString(R.string.move_reading))
        working = lifecycleScope.launch {
            try {
                val preview = withContext(Dispatchers.IO) {
                    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    runCatching { contentResolver.takePersistableUriPermission(uri, flags) }
                    // Prima si scrive ciò che aspetta: altrimenti la copia sarebbe indietro.
                    Repo.scan()
                    val source = Repo.folderTree ?: throw IOException(getString(R.string.banner_gone))
                    if (Repo.unwritten) throw IOException(getString(R.string.move_unwritten))
                    val from = AlberoDocumenti(this@MoveFolder, source)
                    val to = AlberoDocumenti(this@MoveFolder, uri)
                    if (source == uri || Trasloco.sovrapposte(from.percorso, to.percorso) ||
                        ((from.percorso == null || to.percorso == null) && Trasloco.stessaCartella(from, to))
                    ) throw IOException(getString(R.string.move_same))
                    Preview(from, to, Trasloco.piano(from, to), to.liberi())
                }
                prefs.edit().putString(DESTINATION, uri.toString()).commit()
                show(preview)
            } catch (e: IOException) {
                start(e.message)
            }
        }
    }

    private fun show(p: Preview) {
        clear(PREVIEW)
        text(getString(R.string.move_from_to, p.from.percorso?.let(::short) ?: "?", p.to.percorso?.let(::short) ?: "?"))
        val size = Formatter.formatFileSize(this, p.plan.byte)
        val free = p.free?.let { Formatter.formatFileSize(this, it) } ?: getString(R.string.move_unknown)
        text(getString(R.string.move_counts, p.plan.nuovi.size, p.plan.uguali.size, p.plan.diversi.size, size, free))
        if (p.plan.soloLa > 0) text(getString(R.string.move_in_use, p.plan.soloLa))
        if (p.plan.diversi.isNotEmpty()) text(getString(R.string.move_different, p.plan.diversi.joinToString("\n") { "• $it" }))
        text(getString(R.string.move_keeps))
        if (!Trasloco.spazioSufficiente(p.plan, p.free)) {
            text(getString(R.string.move_no_space))
        } else {
            button(R.string.move_copy) { if (p.plan.diversi.isEmpty()) copy(p, emptyMap()) else choose(p) }
        }
        button(R.string.cancel) { forget(); start() }
    }

    /** Una per una: spuntata vuol dire tenerle entrambe. */
    private fun choose(p: Preview) {
        val names = p.plan.diversi.toTypedArray()
        val both = BooleanArray(names.size) { true }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.move_choose_title)
            .setMultiChoiceItems(names, both) { _, at, checked -> both[at] = checked }
            .setPositiveButton(R.string.move_copy) { _, _ ->
                copy(p, names.indices.associate {
                    names[it] to if (both[it]) Trasloco.Scelta.ENTRAMBE else Trasloco.Scelta.DESTINAZIONE
                })
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun copy(p: Preview, choices: Map<String, Trasloco.Scelta>) {
        clear(PREVIEW)
        val progress = TextView(this).apply { setText(R.string.move_copying) }
        page.addView(progress)
        button(R.string.move_stop) { working?.cancel() }
        working = lifecycleScope.launch {
            try {
                val missing = withContext(Dispatchers.IO) {
                    Trasloco.copia(p.from, p.to, Trasloco.piano(p.from, p.to), choices, { !isActive }) { done, total ->
                        runOnUiThread { progress.text = getString(R.string.move_progress, done, total) }
                    }
                    ensureActive()
                    Trasloco.mancanti(p.from, p.to, choices)
                }
                if (missing.isEmpty()) verified(p, choices) else start(getString(R.string.move_changed))
            } catch (e: IOException) {
                start(getString(R.string.move_failed, e.message))
            }
        }.also { job -> job.invokeOnCompletion { if (job.isCancelled) runOnUiThread { start(getString(R.string.move_stopped)) } } }
    }

    private fun verified(p: Preview, choices: Map<String, Trasloco.Scelta>) {
        clear(PREVIEW)
        text(getString(R.string.move_verified, p.plan.totale))
        text(getString(R.string.move_switch_text, p.to.percorso?.let(::short) ?: "?", p.from.percorso?.let(::short) ?: "?"))
        button(R.string.move_switch) { switch(p, choices) }
        button(R.string.cancel) { forget(); start(getString(R.string.move_not_switched)) }
    }

    private fun switch(p: Preview, choices: Map<String, Trasloco.Scelta>) {
        clear(PREVIEW)
        text(getString(R.string.move_reading))
        working = lifecycleScope.launch {
            try {
                // Un'ultima rilettura: qualcosa può essere cambiato mentre si decideva.
                val ready = withContext(Dispatchers.IO) {
                    Repo.scan()
                    !Repo.unwritten && Trasloco.mancanti(p.from, p.to, choices).isEmpty()
                }
                if (!ready) return@launch start(getString(R.string.move_changed))
                if (!Repo.choose(p.to.tree, keepWritable = p.plan.soloLa == 0)) return@launch start(getString(R.string.folder_refused))
                forget()
                done(p)
            } catch (e: IOException) {
                start(getString(R.string.move_failed, e.message))
            }
        }
    }

    private fun done(p: Preview) {
        finished = p
        clear()
        text(getString(R.string.move_done, p.to.percorso?.let(::short) ?: "?", p.from.percorso?.let(::short) ?: "?"))
        val path = p.to.percorso
        if (ortix != null && path != null && !path.equals(ortix?.percorso, true)) {
            text(getString(R.string.move_tell_ortix))
            button(R.string.move_update_ortix) { asked(centro.richiediCartella(this, path)) }
        } else if (ortix != null) {
            text(getString(R.string.move_ortix_knows))
            button(R.string.move_share) { asked(centro.richiediCondivisione(this)) }
        }
        button(R.string.move_close) { finish() }
    }

    private fun asked(sent: Boolean) {
        if (!sent) Toast.makeText(this, R.string.ortix_failed, Toast.LENGTH_LONG).show()
    }

    private fun forget() {
        prefs.edit().remove(DESTINATION).commit()
    }

    private companion object {
        const val DESTINATION = "destinazione"
        const val PREVIEW = "anteprima"
    }
}
