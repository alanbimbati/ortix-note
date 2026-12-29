package it.ortix.note.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.annotation.RequiresApi
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.omgodse.notally.R
import java.util.Locale

/** Dettatura solo con il riconoscimento del telefono che lavora senza rete. Se non c'è, il tasto non compare. */
object Dictation {
    private const val PERMISSION = 40

    private fun intent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)

    /** Chiama [show] solo se il riconoscimento locale c'è e, dove Android lo dice, se ha già la lingua del telefono. */
    fun ifAvailable(context: Context, show: () -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) show() else checkLanguage(context, show)
    }

    @RequiresApi(33)
    private fun checkLanguage(context: Context, show: () -> Unit) {
        val recognizer = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull() ?: return
        recognizer.checkRecognitionSupport(intent(), context.mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(support: RecognitionSupport) {
                val here = Locale.getDefault().language
                if (support.installedOnDeviceLanguages.any { Locale.forLanguageTag(it.replace('_', '-')).language == here }) show()
                recognizer.destroy()
            }
            override fun onError(error: Int) = recognizer.destroy()
        })
    }

    @RequiresApi(31)
    fun start(activity: Activity, done: (String) -> Unit) {
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), PERMISSION)
            return
        }
        val recognizer = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(activity) }.getOrNull() ?: return fail(activity)
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.listening)
            .setMessage(R.string.dictation_local)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.done) { _, _ -> recognizer.stopListening() }
            .setOnDismissListener { activity.window.decorView.postDelayed({ recognizer.destroy() }, 4000) }
            .create()
        recognizer.setRecognitionListener(object : RecognitionListener {
            private var partial = ""
            private var over = false
            private fun text(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
            private fun end(text: String) {
                if (over) return
                over = true
                if (text.isNotEmpty()) done(text)
                if (!activity.isDestroyed) dialog.dismiss()
            }
            override fun onPartialResults(results: Bundle?) { text(results).takeIf { it.isNotEmpty() }?.let { partial = it; dialog.setMessage(it) } }
            override fun onResults(results: Bundle?) = end(text(results).ifEmpty { partial })
            override fun onError(error: Int) {
                if (partial.isEmpty() && error != SpeechRecognizer.ERROR_CLIENT) {
                    if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) Toast.makeText(activity, R.string.nothing_heard, Toast.LENGTH_SHORT).show() else fail(activity)
                }
                end(partial)
            }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        dialog.show()
        // Annulla non deve aggiungere testo.
        dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).setOnClickListener { recognizer.setRecognitionListener(null); recognizer.cancel(); dialog.dismiss() }
        recognizer.startListening(intent())
    }

    private fun fail(context: Context) = Toast.makeText(context, R.string.dictation_failed, Toast.LENGTH_LONG).show()

    fun onPermission(activity: Activity, code: Int, results: IntArray, done: (String) -> Unit) {
        if (code != PERMISSION || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) start(activity, done)
        else Toast.makeText(activity, R.string.dictation_needs_mic, Toast.LENGTH_LONG).show()
    }
}
