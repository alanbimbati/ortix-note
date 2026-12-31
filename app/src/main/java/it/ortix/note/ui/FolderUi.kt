package it.ortix.note.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.text.InputType
import android.view.LayoutInflater
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.omgodse.notally.R
import com.omgodse.notally.databinding.BannerBinding
import com.omgodse.notally.databinding.DialogKeyBinding
import com.omgodse.notally.databinding.SectionFolderAdvancedBinding
import com.omgodse.notally.databinding.SectionFolderBinding
import it.ortix.centro.CentroOrtix
import it.ortix.note.Repo
import it.ortix.note.Status
import it.ortix.note.sync.Signals
import it.ortix.note.sync.StClient
import it.ortix.note.sync.StState
import it.ortix.note.sync.StView
import kotlinx.coroutines.Dispatchers
import it.ortix.note.sync.syncGuide
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Il selettore di Android. Va creato insieme al fragment. */
class FolderPicker(private val fragment: Fragment) {
    private val open: ActivityResultLauncher<Uri?> = fragment.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) Repo.main.launch {
            val app = fragment.context?.applicationContext
            val ok = Repo.choose(uri)
            if (app != null) Toast.makeText(app, if (!ok) R.string.folder_refused else if (Repo.status.value?.readOnly == true) R.string.folder_read_only_toast else R.string.folder_linked, Toast.LENGTH_LONG).show()
        }
    }

    /** Con Ortix installato la scelta parte dalla sua proposta, `Ortix/Note`; si può cambiare. */
    fun choose() {
        val context = fragment.requireContext()
        val centro = CentroOrtix(context)
        fragment.lifecycleScope.launch {
            val proposed = withContext(Dispatchers.IO) { centro.stato().takeIf { it.disponibile } }
            if (fragment.isAdded) ask(centro, proposed)
        }
    }

    private fun launch(initial: Uri?) {
        runCatching { open.launch(initial) }
            .onFailure { Toast.makeText(fragment.requireContext(), R.string.no_picker, Toast.LENGTH_LONG).show() }
    }

    private fun ask(centro: CentroOrtix, proposed: CentroOrtix.Stato?) {
        val initial = proposed?.takeIf { it.assegnata }?.let { centro.scelta(it) }
            ?.getParcelableExtra<Uri>(DocumentsContract.EXTRA_INITIAL_URI)
        MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(R.string.choose_folder)
            .setMessage(R.string.choose_folder_help)
            .setPositiveButton(R.string.choose) { _, _ -> launch(initial) }
            .setNegativeButton(R.string.cancel, null)
            .apply {
                if (proposed != null && !proposed.assegnata) {
                    setNeutralButton(R.string.move_ask_ortix) { _, _ ->
                        if (!centro.richiediCartella(fragment.requireActivity(), DefaultFolder.path())) Toast.makeText(fragment.requireContext(), R.string.ortix_failed, Toast.LENGTH_LONG).show()
                    }
                }
            }
            .show()
    }
}

/** La striscia sopra le note: dice una cosa alla volta, la più importante. */
fun BannerBinding.show(status: Status?, fragment: Fragment, picker: FolderPicker) {
    val c = root.context
    fun say(text: String, action: Int? = null, run: () -> Unit = {}) {
        root.isVisible = true
        Text.text = text
        Action.isVisible = action != null
        if (action != null) Action.setText(action)
        Action.setOnClickListener { run() }
    }
    when {
        status == null -> root.isVisible = false
        status.folder == null -> say(c.getString(if (status.waiting == 0) R.string.banner_no_folder_empty else R.string.banner_no_folder), R.string.choose_folder) { picker.choose() }
        status.gone -> say(c.getString(R.string.banner_gone), R.string.choose_folder) { picker.choose() }
        status.missing > 0 -> say(c.resources.getQuantityString(R.plurals.banner_missing, status.missing, status.missing), R.string.decide) { askMissing(c) }
        status.conflicts > 0 -> say(c.resources.getQuantityString(R.plurals.banner_conflicts, status.conflicts, status.conflicts), R.string.view_) { fragment.startActivity(Intent(c, Conflicts::class.java)) }
        status.readOnly && status.waiting > 0 -> say(c.resources.getQuantityString(R.plurals.banner_only_here, status.waiting, status.waiting), R.string.write_now) { Repo.allowWrites() }
        status.readOnly -> say(c.getString(R.string.banner_read_only))
        status.waiting > 0 -> say(c.resources.getQuantityString(R.plurals.banner_waiting, status.waiting, status.waiting))
        else -> root.isVisible = false
    }
}

private fun askMissing(c: Context) {
    MaterialAlertDialogBuilder(c)
        .setTitle(R.string.missing_title)
        .setMessage(R.string.missing_text)
        .setPositiveButton(R.string.missing_rewrite) { _, _ -> Repo.settleMissing(true) }
        .setNegativeButton(R.string.missing_drop) { _, _ -> Repo.settleMissing(false) }
        .setNeutralButton(R.string.cancel, null)
        .show()
}

/** Syncthing-Fork, il suo vecchio identificativo e l'app originale non più aggiornata. */
private val packages = listOf("com.github.catfriend1.syncthingfork", "com.github.catfriend1.syncthingandroid", "com.nutomic.syncthingandroid")
private fun syncthingApp(c: Context): Intent? = packages.firstNotNullOfOrNull { c.packageManager.getLaunchIntentForPackage(it) }
/** L'app Ortix, che ha Syncthing dentro. */
private fun ortixApp(c: Context): Intent? = c.packageManager.getLaunchIntentForPackage("it.ortix.file")

/** Cartella e Syncthing nelle impostazioni: stato, che cosa significa davvero, come arrivarci. */
class FolderSection(private val fragment: Fragment) {
    private val picker = FolderPicker(fragment)
    private val ortixSection = OrtixSection(fragment)
    private var keyField: ((String?) -> Unit)? = null
    private val export = fragment.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) fragment.lifecycleScope.launch { keyField?.invoke(Repo.keyFromExport(uri)) }
    }
    private val c get() = fragment.requireContext()
    private fun say(text: Int) = Toast.makeText(c, text, Toast.LENGTH_LONG).show()

    fun bind(b: SectionFolderBinding, a: SectionFolderAdvancedBinding) {
        val owner = fragment.viewLifecycleOwner
        b.Folder.setOnClickListener { picker.choose() }
        Repo.status.observe(owner) { s ->
            b.FolderValue.text = when {
                s.folder == null -> c.getString(R.string.no_folder)
                s.gone -> c.getString(R.string.folder_gone, s.folder)
                s.readOnly -> c.getString(R.string.folder_read_only, s.folder)
                else -> ortixSection.assignedLabel ?: s.folder
            }
            a.CopyPath.isVisible = s.folder != null && Repo.folderPath != null
            a.Check.isVisible = s.folder != null
            b.Move.isVisible = s.folder != null && !s.gone
        }
        b.Move.setOnClickListener { fragment.startActivity(Intent(c, MoveFolder::class.java)) }
        b.OpenApp.setOnClickListener { syncthingApp(c)?.let { runCatching { fragment.startActivity(it) } } }
        a.CopyPath.setOnClickListener {
            c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", Repo.folderPath))
            Toast.makeText(c, c.getString(R.string.path_copied, Repo.folderPath), Toast.LENGTH_LONG).show()
        }
        a.Check.setOnClickListener { owner.lifecycleScope.launch { b.StateTitle.setText(R.string.st_checking); Repo.checkSyncthing() } }
        b.EnterKey.setOnClickListener { askKey() }
        a.AddKey.setOnClickListener { askKey() }
        a.ForgetKey.setOnClickListener {
            MaterialAlertDialogBuilder(c).setTitle(R.string.st_forget_title).setMessage(R.string.st_forget_text)
                .setPositiveButton(R.string.st_forget) { _, _ -> fragment.lifecycleScope.launch { Repo.forgetSyncthing() } }
                .setNegativeButton(R.string.cancel, null).show()
        }
        ortixSection.onRead = {
            external(b)
            val s = Repo.status.value
            if (s?.folder != null && !s.gone && !s.readOnly) ortixSection.assignedLabel?.let { b.FolderValue.text = it }
        }
        ortixSection.bind(b)
        Repo.syncthing.observe(owner) { (signals, view) -> show(b, a, signals, view) }
        // Con la chiave lo stato si segue finché la schermata è aperta; senza, si guarda all'ingresso e al ritorno.
        owner.lifecycleScope.launchWhenResumed { do { Repo.checkSyncthing(); delay(10_000) } while (isActive) }
    }

    private fun show(b: SectionFolderBinding, a: SectionFolderAdvancedBinding, signals: Signals, v: StView) {
        val app = syncthingApp(c)
        val ortix = ortixApp(c) != null
        val folder = Repo.status.value?.folder != null
        val hasKey = Repo.hasKey
        b.StateTitle.text = v.title(c)
        b.StateTitle.setTextColor(ContextCompat.getColor(c, when (v.state) { StState.UPDATED -> R.color.good; StState.OFF -> R.color.bad; else -> R.color.plain }))
        val lines = ArrayList<String>()
        v.details.mapTo(lines) { it.text(c) }
        v.warning?.let { lines += c.getString(it) }
        if (folder) {
            if (v.marker && !v.confirmed) lines += c.getString(if (signals.marker?.above == true) R.string.st_marker_above else R.string.st_marker_here, signals.marker?.folderId?.let { " («$it»)" }.orEmpty()) + if (hasKey) "" else " " + c.getString(if (ortix) R.string.st_state_in_ortix else R.string.st_needs_key)
            if (signals.versions) lines += c.getString(R.string.st_versions)
            if (signals.incoming > 0) lines += c.getString(R.string.st_incoming, signals.incoming)
            val guide = syncGuide(v, ortix, app != null).joinToString("\n") { c.getString(it) }
            if (guide.isNotEmpty()) lines += guide
        } else lines += c.getString(R.string.st_no_folder)
        b.StateText.text = lines.joinToString("\n\n")
        external(b)
        b.OpenApp.isVisible = app != null
        // La chiave si chiede in vista solo quando c'è un problema da risolvere; altrimenti è una scelta rara.
        b.EnterKey.isVisible = folder && v.trouble != null
        a.AddKey.isVisible = folder && !hasKey && v.trouble == null
        a.ForgetKey.isVisible = hasKey
    }

    /** Il riquadro del Syncthing esterno si mostra solo a chi lo usa: chiave, app, o un segnale senza risposta di Ortix. */
    private fun external(b: SectionFolderBinding) {
        val marker = Repo.syncthing.value?.second?.marker == true
        b.External.isVisible = Repo.hasKey || syncthingApp(c) != null || (marker && !ortixSection.answers)
    }

    private fun askKey() {
        val b = DialogKeyBinding.inflate(LayoutInflater.from(c))
        b.Port.setText(StClient.PORT.toString())
        b.Key.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        // La chiave non deve finire nello stato salvato dal sistema.
        b.Key.isSaveEnabled = false
        fun error(text: Int?) { b.Error.isVisible = text != null; text?.let(b.Error::setText) }
        keyField = { k -> if (k == null) error(R.string.st_export_no_key) else { b.Key.setText(k); error(null) } }
        b.Paste.setOnClickListener { c.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.let { b.Key.setText(it.trim()) } }
        b.Export.setOnClickListener {
            MaterialAlertDialogBuilder(c).setTitle(R.string.st_export_title).setMessage(R.string.st_export_text)
                .setPositiveButton(R.string.choose) { _, _ -> export.launch(arrayOf("*/*")) }.setNegativeButton(R.string.cancel, null).show()
        }
        val dialog = MaterialAlertDialogBuilder(c).setTitle(R.string.st_key_title).setView(b.root)
            .setPositiveButton(R.string.st_link, null).setNegativeButton(R.string.cancel, null).setOnDismissListener { keyField = null }.show()
        val ok = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        ok.isEnabled = false
        b.Key.doAfterTextChanged { ok.isEnabled = !it.isNullOrBlank(); error(null) }
        ok.setOnClickListener {
            ok.isEnabled = false
            fragment.lifecycleScope.launch {
                val e = Repo.linkSyncthing(b.Key.text.toString(), b.Port.text.toString().toIntOrNull()?.takeIf { it in 1..65535 } ?: StClient.PORT)
                error(e)
                ok.isEnabled = true
                if (e == null) { dialog.dismiss(); say(R.string.st_key_saved) }
            }
        }
    }
}
