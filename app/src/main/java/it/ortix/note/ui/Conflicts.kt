package it.ortix.note.ui

import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.omgodse.notally.R
import com.omgodse.notally.databinding.ActivityConflictsBinding
import com.omgodse.notally.databinding.ItemConflictBinding
import com.omgodse.notally.room.BaseNote
import com.omgodse.notally.room.NotallyDatabase
import it.ortix.note.Repo
import it.ortix.note.core.Choice
import it.ortix.note.core.Diff
import it.ortix.note.core.Merge
import kotlinx.coroutines.launch

/** Le note con più versioni: si vedono entrambe e decide l'utente. Nessuna scelta butta via l'altra versione. */
class Conflicts : AppCompatActivity() {
    private lateinit var binding: ActivityConflictsBinding
    private var turn = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityConflictsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.Toolbar.setNavigationOnClickListener { finish() }
        NotallyDatabase.getDatabase(application).getBaseNoteDao().getConflicts().observe(this) { show(it.filter { n -> n.copies > 0 }) }
    }

    private fun show(notes: List<BaseNote>) {
        val now = ++turn
        lifecycleScope.launch {
            val ready = notes.flatMap { n -> Repo.get(n.id)?.copies.orEmpty().mapNotNull { c -> Repo.versions(n.id, c)?.let { Triple(n, c, it) } } }
            if (now != turn) return@launch
            binding.List.removeAllViews()
            binding.Empty.isVisible = ready.isEmpty()
            for ((note, copy, both) in ready) add(note, copy, both.first, both.second)
        }
    }

    private fun add(note: BaseNote, copy: String, main: String, other: String) {
        val b = ItemConflictBinding.inflate(layoutInflater, binding.List, true)
        b.Title.text = note.title
        b.Copy.text = copy
        val a = main.lines()
        val c = other.lines()
        val same = Diff.matches(a, c)
        paint(b.Main, a, same?.map { it.first }?.toSet())
        paint(b.Other, c, same?.map { it.second }?.toSet())
        val merged = Merge.two(main, other) != null
        b.Hint.setText(if (merged) R.string.conflict_can_merge else R.string.conflict_doubt)
        b.Merge.isVisible = merged
        b.BothInOne.isVisible = !merged
        fun on(view: TextView, act: suspend () -> Unit) = view.setOnClickListener {
            for (v in listOf(b.Merge, b.KeepMain, b.KeepOther, b.BothInOne, b.Separate)) v.isEnabled = false
            lifecycleScope.launch { act() }
        }
        on(b.Merge) { Repo.merge(note.id) }
        on(b.KeepMain) { Repo.resolve(note.id, copy, Choice.MAIN) }
        on(b.KeepOther) { Repo.resolve(note.id, copy, Choice.COPY) }
        on(b.BothInOne) { Repo.resolve(note.id, copy, Choice.BOTH_IN_ONE) }
        on(b.Separate) { Repo.resolve(note.id, copy, Choice.SEPARATE) }
    }

    /** Evidenzia le righe che nell'altra versione non ci sono. */
    private fun paint(view: TextView, lines: List<String>, same: Set<Int>?) {
        val color = ContextCompat.getColor(this, R.color.highlight)
        val out = SpannableStringBuilder()
        lines.take(MAX).forEachIndexed { n, l ->
            val at = out.length
            out.append(l)
            if (same != null && n !in same && l.isNotEmpty()) out.setSpan(BackgroundColorSpan(color), at, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            out.append('\n')
        }
        if (lines.size > MAX) out.append("…")
        view.text = out.trimEnd()
    }

    private companion object { const val MAX = 400 }
}
