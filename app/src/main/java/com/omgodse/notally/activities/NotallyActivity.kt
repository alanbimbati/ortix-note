package com.omgodse.notally.activities

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Observer
import androidx.lifecycle.lifecycleScope
import androidx.transition.Transition
import androidx.transition.TransitionManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.transition.MaterialFade
import com.omgodse.notally.R
import com.omgodse.notally.databinding.ActivityNotallyBinding
import com.omgodse.notally.miscellaneous.Constants
import com.omgodse.notally.miscellaneous.Operations
import com.omgodse.notally.miscellaneous.add
import com.omgodse.notally.preferences.TextSize
import com.omgodse.notally.room.Folder
import com.omgodse.notally.room.Type
import com.omgodse.notally.viewmodels.NotallyModel
import it.ortix.note.Repo
import it.ortix.note.core.Edit
import it.ortix.note.core.Engine
import it.ortix.note.ui.Conflicts
import it.ortix.note.ui.Dictation
import kotlinx.coroutines.launch
import java.text.DateFormat

abstract class NotallyActivity(private val type: Type) : AppCompatActivity() {

    internal lateinit var binding: ActivityNotallyBinding
    internal val model: NotallyModel by viewModels()

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (model.searchEnabled.value) {
            model.closeSearch()
        } else super.onBackPressed()
    }


    override fun finish() {
        model.leaving = true
        Repo.main.launch { model.saveNote() }
        Repo.saveDraft(model.token, null)
        super.finish()
    }

    /** Anche se il sistema chiude l'app in secondo piano, ciò che si è scritto è già nel database. */
    override fun onStop() {
        super.onStop()
        if (!isFinishing && !model.isFirstInstance) Repo.main.launch { model.saveNote() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong("id", model.id)
        outState.putString("token", model.token)
    }


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        model.type = type
        model.marker.color = ContextCompat.getColor(this, R.color.highlight)
        binding = ActivityNotallyBinding.inflate(layoutInflater)
        setContentView(binding.root)

        lifecycleScope.launch {
            if (model.isFirstInstance) {
                savedInstanceState?.getString("token")?.let { model.token = it }
                val persistedId = savedInstanceState?.getLong("id")?.takeIf { it != 0L } ?: Repo.draft(model.token)
                val selectedId = intent.getLongExtra(Constants.SelectedBaseNote, 0L)
                model.setState(if (persistedId != 0L) persistedId else selectedId)

                if (model.isNewNote && savedInstanceState == null && intent.action == Intent.ACTION_SEND) {
                    handleSharedNote()
                }

                model.isFirstInstance = false
            }

            initialiseBinding()
            setupListeners()
            setStateFromModel()

            configureUI()
            binding.ScrollView.visibility = View.VISIBLE
            followChanges()
        }
    }


    /** La stessa nota può cambiare fuori mentre è aperta. */
    private fun followChanges() {
        lifecycleScope.launch { Repo.changes.collect { ids -> if (model.id in ids) model.saveNote() } }

        model.reloaded.observe(this) { event ->
            event.handle {
                binding.EnterTitle.setText(model.title)
                refreshItems()
                Toast.makeText(this, R.string.updated_from_folder, Toast.LENGTH_SHORT).show()
            }
        }
        model.left.observe(this) { event ->
            event.handle { type ->
                if (type != null) {
                    val activity = if (type == Type.LIST) MakeList::class.java else TakeNote::class.java
                    startActivity(Intent(this, activity).putExtra(Constants.SelectedBaseNote, model.id))
                } else Toast.makeText(this, R.string.cant_find_note, Toast.LENGTH_LONG).show()
                super.finish()
            }
        }
        model.copies.observe(this) { copies -> binding.Copies.isVisible = copies > 0 }
        binding.Copies.setOnClickListener { startActivity(Intent(this, Conflicts::class.java)) }
    }

    /** Salva poco dopo che si è smesso di scrivere. Una nota nuova senza titolo aspetta, perché il nome viene dalla prima riga. */
    private val autosave = Runnable { if (model.id != 0L || model.title.isNotBlank()) Repo.main.launch { model.saveNote() } }

    internal fun changed() {
        binding.root.removeCallbacks(autosave)
        binding.root.postDelayed(autosave, 3000)
    }


    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_SELECT_LABELS && resultCode == RESULT_OK) {
            val list = data?.getStringArrayListExtra(SelectLabels.SELECTED_LABELS)
            if (list != null && list != model.labels.value) {
                model.labels.value = list
                changed()
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        Dictation.onPermission(this, requestCode, grantResults, ::dictated)
    }


    abstract fun configureUI()

    /** Testo dettato: la nota lo mette al cursore, la lista ne fa voci. */
    abstract fun dictated(text: String)

    open fun refreshItems() {}

    open fun setupListeners() {
        binding.EnterTitle.doAfterTextChanged { text ->
            model.title = requireNotNull(text).trim().toString()
            changed()
        }
    }

    open fun setStateFromModel() {
        val formatter = DateFormat.getDateInstance(DateFormat.FULL)
        binding.DateCreated.text = formatter.format(model.timestamp)

        binding.EnterTitle.setText(model.title)

        binding.EnterBody.setEditableFactory(object : Editable.Factory() {

            override fun newEditable(source: CharSequence?): Editable {
                return model.body
            }
        })
        val end = model.body.getSpanEnd(model.marker)
        if (end != -1) {
            binding.EnterBody.requestFocus()
            binding.EnterBody.setSelection(end)
        }
    }


    private fun handleSharedNote() {
        val title = intent.getStringExtra(Intent.EXTRA_SUBJECT)

        val string = intent.getStringExtra(Intent.EXTRA_TEXT)
        val charSequence = intent.getCharSequenceExtra(Operations.extraCharSequence)
        val body = charSequence ?: string

        if (body != null) {
            model.body = Editable.Factory.getInstance().newEditable(body)
        }
        if (title != null) {
            model.title = title
        }
    }


    private fun share() {
        val body = when (type) {
            Type.NOTE -> model.body
            Type.LIST -> Operations.getBody(model.items)
        }
        Operations.shareNote(this, model.title, body)
    }

    private fun label() {
        val intent = Intent(this, SelectLabels::class.java)
        intent.putStringArrayListExtra(SelectLabels.SELECTED_LABELS, model.labels.value)
        startActivityForResult(intent, REQUEST_SELECT_LABELS)
    }

    private fun leave(action: (id: Long) -> Unit) {
        model.leaving = true
        Repo.saveDraft(model.token, null)
        Repo.main.launch { model.leave(action) }
        super.finish()
    }

    private fun delete() = leave { Repo.trash(listOf(it)) }

    private fun restore() = leave { Repo.restore(listOf(it)) }

    private fun archive() = leave { Repo.change(listOf(it), Edit(archived = true)) }

    private fun deleteForever() {
        MaterialAlertDialogBuilder(this)
            .setMessage(R.string.delete_note_forever)
            .setPositiveButton(R.string.delete) { _, _ -> leave { Repo.purge(listOf(it)) } }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }


    private fun setupColor() {
        model.color.observe(this, Observer { color ->
            val colorInt = Operations.extractColor(color, this)
            window.statusBarColor = colorInt
            binding.root.setBackgroundColor(colorInt)
            binding.RecyclerView.setBackgroundColor(colorInt)
            binding.Toolbar.backgroundTintList = ColorStateList.valueOf(colorInt)
            binding.Search.backgroundTintList = ColorStateList.valueOf(colorInt)
        })
    }


    private fun setupSearch() {
        binding.Search.setNavigationOnClickListener { onBackPressed() }

        val menu = binding.Search.menu
        menu.add(R.string.previous, R.drawable.previous) { model.findPrevious() }
        menu.add(R.string.next, R.drawable.next) { model.findNext() }

        val manager = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager

        val transition = MaterialFade()
        transition.secondaryAnimatorProvider = null
        transition.addListener(object : Transition.TransitionListener {

            override fun onTransitionEnd(transition: Transition) {
                if (binding.Search.visibility == View.VISIBLE) {
                    binding.EnterSearchKeyword.requestFocus()
                    manager.showSoftInput(binding.EnterSearchKeyword, InputMethodManager.SHOW_IMPLICIT)
                } else {
                    binding.EnterSearchKeyword.text.clear()
                    manager.hideSoftInputFromWindow(binding.EnterSearchKeyword.windowToken, 0)
                }
            }

            override fun onTransitionStart(transition: Transition) {}

            override fun onTransitionCancel(transition: Transition) {}

            override fun onTransitionPause(transition: Transition) {}

            override fun onTransitionResume(transition: Transition) {}
        })

        model.searchEnabled.observe(this, Observer { enabled ->
            TransitionManager.beginDelayedTransition(binding.ToolbarContainer, transition)
            if (enabled) {
                binding.Search.visibility = View.VISIBLE
            } else {
                binding.Search.visibility = View.GONE
            }
        })

        model.searchBus.observe(this) { event ->
            event.handle { end ->
                binding.EnterBody.requestFocus()
                binding.EnterBody.setSelection(end)
            }
        }

        binding.EnterSearchKeyword.setText(model.query)
        binding.EnterSearchKeyword.doAfterTextChanged { text ->
            model.query = requireNotNull(text).trim().toString()
        }

        binding.EnterSearchKeyword.setOnEditorActionListener { _, actionId, event ->
            val searchPressed = (actionId == EditorInfo.IME_ACTION_SEARCH)
            val enterPressed = if (event != null) {
                event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            } else false

            if (searchPressed || enterPressed) {
                model.findNext()
            }

            return@setOnEditorActionListener false
        }
    }

    private fun setupToolbar() {
        binding.Toolbar.setNavigationOnClickListener { finish() }

        val menu = binding.Toolbar.menu

        val pin = menu.add(R.string.pin, R.drawable.pin) { model.togglePin(); changed() }
        model.pinned.observe(this, Observer { pinned ->
            bindPinned(pin, pinned)
        })

        menu.add(R.string.share, R.drawable.share) { share() }
        menu.add(R.string.labels, R.drawable.label) { label() }
        if (model.type == Type.NOTE) {
            menu.add(R.string.search, R.drawable.search) { model.searchEnabled.value = true }
        }
        // Il tasto c'è solo se il telefono riconosce la voce senza rete.
        Dictation.ifAvailable(this) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                menu.add(R.string.dictate, R.drawable.mic) { Dictation.start(this, ::dictated) }
            }
        }
        addToMenu(menu)

        when (model.folder) {
            Folder.NOTES -> {
                menu.add(R.string.delete, R.drawable.delete) { delete() }
                menu.add(R.string.archive, R.drawable.archive) { archive() }
            }
            Folder.DELETED -> {
                menu.add(R.string.restore, R.drawable.restore) { restore() }
                menu.add(R.string.delete_forever, R.drawable.delete) { deleteForever() }
            }
            Folder.ARCHIVED -> {
                menu.add(R.string.delete, R.drawable.delete) { delete() }
                menu.add(R.string.unarchive, R.drawable.unarchive) { restore() }
            }
        }
    }

    open fun addToMenu(menu: android.view.Menu) {}

    private fun initialiseBinding() {
        when (type) {
            Type.NOTE -> {
                binding.AddItem.visibility = View.GONE
                binding.RecyclerView.visibility = View.GONE
            }
            Type.LIST -> {
                binding.EnterBody.visibility = View.GONE
            }
        }

        val bodySize = TextSize.getDisplayBodySize(model.textSize)

        binding.EnterTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.getEditTitleSize(model.textSize))
        binding.DateCreated.setTextSize(TypedValue.COMPLEX_UNIT_SP, bodySize)
        binding.Copies.setTextSize(TypedValue.COMPLEX_UNIT_SP, bodySize)
        binding.EnterBody.setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.getEditBodySize(model.textSize))

        model.labels.observe(this, Observer { labels ->
            Operations.bindLabels(binding.LabelGroup, labels, bodySize)
        })

        setupColor()
        setupToolbar()
        setupSearch()

        binding.root.isSaveFromParentEnabled = false

        binding.EnterBody.filters = arrayOf(InputFilter { source, start, end, dest, _, _ ->
            val room = Engine.MAX_SIZE - 10_000
            if (end == start || (dest.length + end - start) * 3L < room || dest.toString().toByteArray().size + source.substring(start, end).toByteArray().size < room) null
            else { Toast.makeText(this, R.string.too_long, Toast.LENGTH_LONG).show(); "" }
        })
    }


    private fun bindPinned(item: MenuItem, pinned: Boolean) {
        val icon: Int
        val title: Int
        if (pinned) {
            icon = R.drawable.unpin
            title = R.string.unpin
        } else {
            icon = R.drawable.pin
            title = R.string.pin
        }
        item.setTitle(title)
        item.setIcon(icon)
    }

    companion object {
        private const val REQUEST_SELECT_LABELS = 33
    }
}