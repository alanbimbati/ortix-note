package com.omgodse.notally.activities

import android.content.Intent
import android.net.Uri
import android.text.style.URLSpan
import android.util.Patterns
import android.view.ActionMode
import android.view.GestureDetector
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.omgodse.notally.LinkMovementMethod
import com.omgodse.notally.R
import com.omgodse.notally.miscellaneous.add
import com.omgodse.notally.miscellaneous.setOnNextAction
import com.omgodse.notally.room.Type
import it.ortix.note.core.MdDoc
import it.ortix.note.ui.Markdown

class TakeNote : NotallyActivity(Type.NOTE) {

    override fun configureUI() {
        binding.EnterTitle.setOnNextAction {
            binding.EnterBody.requestFocus()
        }

        setupEditor()

        if (model.isNewNote) {
            binding.EnterBody.requestFocus()
        }
    }


    override fun dictated(text: String) {
        val at = binding.EnterBody.selectionEnd.let { if (it < 0) model.body.length else it }
        val space = if (at > 0 && !model.body[at - 1].isWhitespace()) " " else ""
        model.body.insert(at, space + text)
    }

    private fun setupEditor() {
        setupMovementMethod()
        setupCheckboxes()
        Markdown.attach(binding.EnterBody)
        binding.EnterBody.doAfterTextChanged { changed() }

        binding.EnterBody.customSelectionActionModeCallback = object : ActionMode.Callback {
            override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?) = false

            override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?) = false

            override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean {
                binding.EnterBody.isActionModeOn = true
                // Try block is there because this will crash on MiUI as Xiaomi has a broken ActionMode implementation
                try {
                    if (menu != null) {
                        menu.add(R.string.bold, 0) {
                            format("**")
                            mode?.finish()
                        }
                        menu.add(R.string.link, 0) {
                            link()
                            mode?.finish()
                        }
                        menu.add(R.string.italic, 0) {
                            format("*")
                            mode?.finish()
                        }
                        menu.add(R.string.monospace, 0) {
                            format("`")
                            mode?.finish()
                        }
                        menu.add(R.string.strikethrough, 0) {
                            format("~~")
                            mode?.finish()
                        }
                    }
                } catch (exception: Exception) {
                    exception.printStackTrace()
                }
                return true
            }

            override fun onDestroyActionMode(mode: ActionMode?) {
                binding.EnterBody.isActionModeOn = false
            }
        }
    }

    private fun setupMovementMethod() {
        val items = arrayOf(getString(R.string.edit), getString(R.string.open_link))
        val movementMethod = LinkMovementMethod { span ->
            MaterialAlertDialogBuilder(this)
                .setItems(items) { _, which -> if (which == 1) open(span) }
                .show()
        }
        binding.EnterBody.movementMethod = movementMethod
    }


    private fun open(span: URLSpan) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(span.url)))
        } catch (exception: Exception) {
            Toast.makeText(this, R.string.cant_open_link, Toast.LENGTH_LONG).show()
        }
    }

    /** Un tocco sulla casella la spunta, altrove mette il cursore come sempre. */
    private fun setupCheckboxes() {
        val view = binding.EnterBody
        val taps = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(event: MotionEvent): Boolean {
                val layout = view.layout ?: return false
                val x = event.x - view.totalPaddingLeft + view.scrollX
                val line = layout.getLineForVertical((event.y - view.totalPaddingTop + view.scrollY).toInt())
                if (x > layout.getLineRight(line)) return false
                val (at, new) = MdDoc.toggleAt(model.body, layout.getOffsetForHorizontal(line, x)) ?: return false
                model.body.replace(at, at + 1, new.toString())
                return true
            }
        })
        view.setOnTouchListener { _, event -> taps.onTouchEvent(event) }
    }

    private fun selection(function: (start: Int, end: Int) -> Unit) {
        val start = binding.EnterBody.selectionStart
        val end = binding.EnterBody.selectionEnd
        if (start in 0 until end) function(start, end)
    }

    private fun format(mark: String) = selection { start, end -> Markdown.toggle(model.body, start, end, mark) }

    private fun link() = selection { start, end ->
        val text = model.body.substring(start, end)
        val url = getURLFrom(text).takeIf { it != text || it.contains("://") }
        model.body.replace(start, end, "[$text](${url.orEmpty()})")
        if (url == null) binding.EnterBody.setSelection(start + text.length + 3)
    }


    companion object {

        fun getURLFrom(text: String): String {
            return when {
                text.matches(Patterns.PHONE.toRegex()) -> "tel:$text"
                text.matches(Patterns.EMAIL_ADDRESS.toRegex()) -> "mailto:$text"
                text.matches(Patterns.DOMAIN_NAME.toRegex()) -> "http://$text"
                else -> text
            }
        }
    }
}