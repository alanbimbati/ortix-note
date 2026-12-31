package it.ortix.note.ui

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.omgodse.notally.R
import it.ortix.centro.CentroOrtix
import it.ortix.note.Repo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** La cartella di partenza è `Ortix/Note`: la conferma si dà in Ortix, poi Note la usa da sola. */
object DefaultFolder {
    private const val ASKED = "ortixProposed"
    private var moving = false
    private var asking = false

    @Suppress("DEPRECATION")
    fun path(): String = File(Environment.getExternalStorageDirectory(), "Ortix/Note").path

    /** Solo per chi non ha ancora una cartella: chi l'ha scelta resta com'è. */
    fun check(activity: AppCompatActivity) {
        if (Repo.folderTree != null || moving) return
        val app = activity.applicationContext
        activity.lifecycleScope.launch {
            val centro = CentroOrtix(app)
            val state = withContext(Dispatchers.IO) { if (centro.contratto() > 0) centro.stato() else null }
            if (state == null || !state.disponibile || Repo.folderTree != null || moving) return@launch
            if (state.assegnata) {
                // Assegnata in Ortix (confermata ora, o arrivata da un altro dispositivo): si usa senza altri tocchi.
                val uri = withContext(Dispatchers.IO) { centro.accesso(state)?.uri } ?: return@launch
                use(activity, uri)
            } else ask(activity)
        }
    }

    private fun ask(activity: AppCompatActivity) {
        val prefs = activity.getSharedPreferences("ortix", Context.MODE_PRIVATE)
        if (prefs.getBoolean(ASKED, false) || asking) return
        asking = true
        // La proposta si considera vista solo con una risposta: chiuderla per sbaglio non la consuma.
        fun answered() = prefs.edit().putBoolean(ASKED, true).apply()
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.default_title)
            .setMessage(R.string.default_text)
            .setPositiveButton(R.string.move_ask_ortix) { _, _ ->
                answered()
                if (!CentroOrtix(activity).richiediCartella(activity, path())) Toast.makeText(activity, R.string.ortix_failed, Toast.LENGTH_LONG).show()
            }
            .setNegativeButton(R.string.default_later) { _, _ -> answered() }
            .setOnDismissListener { asking = false }
            .show()
    }

    fun use(activity: Activity, uri: Uri) {
        if (moving) return
        moving = true
        val app = activity.applicationContext
        Repo.main.launch {
            val left = try { Repo.moveIn(uri) } finally { moving = false }
            when {
                left == null -> Toast.makeText(app, R.string.folder_refused, Toast.LENGTH_LONG).show()
                left > 0 -> Toast.makeText(app, app.resources.getQuantityString(R.plurals.banner_waiting, left, left), Toast.LENGTH_LONG).show()
                !activity.isFinishing && !activity.isDestroyed -> MaterialAlertDialogBuilder(activity)
                    .setMessage(R.string.default_done)
                    .setPositiveButton(R.string.ortix_share) { _, _ ->
                        if (!CentroOrtix(activity).richiediCondivisione(activity)) Toast.makeText(app, R.string.ortix_failed, Toast.LENGTH_LONG).show()
                    }
                    .setNegativeButton(R.string.default_close, null)
                    .show()
            }
        }
    }
}
