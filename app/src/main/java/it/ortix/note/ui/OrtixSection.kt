package it.ortix.note.ui

import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import android.content.Intent
import com.omgodse.notally.R
import com.omgodse.notally.databinding.SectionFolderBinding
import it.ortix.centro.CentroOrtix
import it.ortix.note.Repo
import it.ortix.note.sync.OrtixView
import it.ortix.note.sync.OrtixView.Action
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lo stato della cartella delle note letto da Ortix, e le richieste che si possono fargli. */
class OrtixSection(private val fragment: Fragment) {

    private class Read(
        val view: OrtixView, val state: CentroOrtix.Stato?, val devices: List<CentroOrtix.Dispositivo>,
        val conflicts: List<CentroOrtix.Conflitto>,
    )

    private val c get() = fragment.requireContext()
    private var last: Read? = null
    private var job: Job? = null
    private var failed = false
    private var binding: SectionFolderBinding? = null
    /** Chi mostra il resto della sezione deve sapere se Ortix risponde. */
    var onRead: () -> Unit = {}
    val answers get() = last?.view?.answers == true
    var assignedLabel: String? = null
        private set

    private val picker = fragment.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        it.data?.data?.let { uri -> DefaultFolder.use(fragment.requireActivity(), uri) }
    }

    fun bind(b: SectionFolderBinding) {
        binding = b
        val centro = CentroOrtix(c)
        val owner = fragment.viewLifecycleOwner
        var observer: Any? = null
        owner.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    observer = centro.osserva { reload() }
                    reload()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    centro.smetti(observer)
                    observer = null
                }
                Lifecycle.Event.ON_DESTROY -> binding = null
                else -> {}
            }
        })
        Repo.status.observe(owner) { reload() }
    }

    fun reload() {
        if (binding == null) return
        val app = c.applicationContext
        val chosen = Repo.status.value?.folder != null
        val folder = Repo.folderPath
        val tree = Repo.folderUri
        job?.cancel()
        job = fragment.viewLifecycleOwner.lifecycleScope.launch {
            val read = withContext(Dispatchers.IO) {
                val centro = CentroOrtix(app)
                val installed = CentroOrtix.impronta(app, CentroOrtix.PACCHETTO) != null
                val contract = centro.contratto()
                val state = if (contract > 0) centro.stato() else null
                val own = folder?.takeIf { contract >= 2 }?.let(centro::cartella)
                val view = OrtixView.of(installed, contract, state, chosen, folder, state?.uri != null && state.uri == tree, own)
                // Dispositivi e conflitti solo della cartella che Note sta usando.
                val devices = when {
                    view.kind == OrtixView.Kind.SAME -> centro.dispositivi()
                    view.kind == OrtixView.Kind.OTHER && own != null -> centro.dispositivi(own.percorso)
                    else -> emptyList()
                }
                val conflicts = when {
                    view.kind == OrtixView.Kind.SAME -> centro.conflitti()
                    view.kind == OrtixView.Kind.OTHER && own != null -> centro.conflitti(own.percorso)
                    else -> emptyList()
                }
                Read(view, state, devices, conflicts)
            }
            if (read.view.kind != last?.view?.kind) failed = false
            last = read
            show(read)
            // Con l'accesso dato da Ortix Android non dice il percorso: lo dice Ortix.
            assignedLabel = read.state?.percorso?.takeIf { read.view.kind == OrtixView.Kind.SAME }?.let(::short)
            onRead()
        }
    }

    private fun show(r: Read) {
        val b = binding ?: return
        val v = r.view
        b.OrtixTitle.isVisible = v.title != null
        v.title?.let(b.OrtixTitle::setText)
        b.OrtixTitle.setTextColor(ContextCompat.getColor(c, if (v.title == R.string.ortix_updated) R.color.good else R.color.plain))
        val lines = ArrayList<String>()
        when (v.kind) {
            OrtixView.Kind.MISSING -> lines += c.getString(R.string.ortix_missing)
            OrtixView.Kind.NO_ANSWER -> lines += c.getString(R.string.ortix_no_answer)
            else -> {
                v.otherFolder?.let { lines += c.getString(R.string.ortix_other_folder, short(it)) }
                // Ortix 0.9.0 per «non collegata» ripete il titolo: non si scrive due volte.
                if (v.explanation.isNotEmpty() && v.explanation != v.title?.let(c::getString)) lines += v.explanation
            }
        }
        if (r.devices.isNotEmpty()) lines += r.devices.joinToString("\n") { "${it.nome}: ${c.getString(OrtixView.device(it.collegato, it.aggiornato))}" }
        if (r.conflicts.isNotEmpty()) lines += c.resources.getQuantityString(R.plurals.ortix_conflicts, r.conflicts.size, r.conflicts.size) +
            r.conflicts.joinToString("") { "\n${it.copia} – ${it.originale}" }
        // L'avviso vale solo se c'è una cartella che Ortix può tenere uguale altrove.
        if (v.title != null && (v.kind == OrtixView.Kind.SAME || v.kind == OrtixView.Kind.OTHER)) lines += c.getString(R.string.ortix_not_backup)
        if (failed) lines += c.getString(R.string.ortix_failed)
        b.OrtixText.text = lines.joinToString("\n\n")
        val actions = if (failed && Action.OPEN !in v.actions) v.actions + Action.OPEN else v.actions
        val buttons = mapOf(
            b.OrtixUse to listOf(Action.USE_ASSIGNED, Action.MOVE_TO_ASSIGNED, Action.REQUEST),
            b.OrtixTell to listOf(Action.TELL_ORTIX),
            b.OrtixShare to listOf(Action.SHARE),
            b.OrtixRevoke to listOf(Action.REVOKE),
            b.OpenOrtix to listOf(Action.OPEN),
        )
        for ((button: TextView, mine) in buttons) {
            val action = actions.firstOrNull { it in mine }
            button.isVisible = action != null
            button.setOnClickListener { action?.let { run(it, r) } }
        }
    }

    private fun run(action: Action, r: Read) {
        val activity = fragment.requireActivity()
        val centro = CentroOrtix(activity)
        val sent = when (action) {
            Action.USE_ASSIGNED -> return useAssigned(centro, r.state ?: return)
            Action.MOVE_TO_ASSIGNED -> return fragment.startActivity(Intent(activity, MoveFolder::class.java))
            Action.REQUEST -> centro.richiediCartella(activity, Repo.folderPath ?: DefaultFolder.path())
            Action.TELL_ORTIX -> centro.richiediCartella(activity, Repo.folderPath)
            Action.SHARE -> centro.richiediCondivisione(activity)
            Action.REVOKE -> centro.richiediRevoca(activity)
            Action.OPEN -> return open()
        }
        if (!sent) {
            failed = true
            show(r)
        }
    }

    /** Senza cartella non c'è niente da spostare: si usa l'accesso di Ortix, o il selettore di Android. */
    private fun useAssigned(centro: CentroOrtix, state: CentroOrtix.Stato) {
        val uri = centro.accesso(state)?.uri
        if (uri != null) return DefaultFolder.use(fragment.requireActivity(), uri)
        runCatching { picker.launch(centro.scelta(state)) }
            .onFailure { Toast.makeText(c, R.string.no_picker, Toast.LENGTH_LONG).show() }
    }

    private fun open() {
        val intent = c.packageManager.getLaunchIntentForPackage(CentroOrtix.PACCHETTO) ?: return
        runCatching { fragment.startActivity(intent) }
    }

    private fun short(path: String) = path.replace(Regex("^/storage/emulated/\\d+/"), "")
}
