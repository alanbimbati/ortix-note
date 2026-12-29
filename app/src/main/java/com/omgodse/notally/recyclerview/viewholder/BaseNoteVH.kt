package com.omgodse.notally.recyclerview.viewholder

import android.text.format.DateUtils
import android.util.TypedValue
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.omgodse.notally.R
import com.omgodse.notally.databinding.RecyclerBaseNoteBinding
import com.omgodse.notally.miscellaneous.Operations
import com.omgodse.notally.preferences.DateFormat
import com.omgodse.notally.preferences.TextSize
import com.omgodse.notally.recyclerview.ItemListener
import com.omgodse.notally.room.BaseNote
import com.omgodse.notally.room.Color
import com.omgodse.notally.room.ListItem
import com.omgodse.notally.room.Type
import it.ortix.note.core.Problem
import it.ortix.note.ui.Markdown
import java.util.Date

class BaseNoteVH(
    private val binding: RecyclerBaseNoteBinding,
    private val dateFormat: String,
    private val textSize: String,
    private val maxItems: Int,
    maxLines: Int,
    maxTitle: Int,
    listener: ItemListener,
    private val fullFormat: java.text.DateFormat
) : RecyclerView.ViewHolder(binding.root) {

    val bodySize = TextSize.getDisplayBodySize(textSize)

    init {
        binding.Title.setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.getDisplayTitleSize(textSize))
        binding.Date.setTextSize(TypedValue.COMPLEX_UNIT_SP, bodySize)
        binding.Note.setTextSize(TypedValue.COMPLEX_UNIT_SP, bodySize)
        binding.Info.setTextSize(TypedValue.COMPLEX_UNIT_SP, bodySize)

        binding.LinearLayout.children.forEach { view ->
            view as TextView
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, bodySize)
        }

        binding.Title.maxLines = maxTitle
        binding.Note.maxLines = maxLines

        binding.root.setOnClickListener {
            listener.onClick(adapterPosition)
        }

        binding.root.setOnLongClickListener {
            listener.onLongClick(adapterPosition)
            return@setOnLongClickListener true
        }
    }

    fun updateCheck(checked: Boolean) {
        binding.root.isChecked = checked
    }

    fun bind(baseNote: BaseNote, checked: Boolean) {
        updateCheck(checked)

        when (baseNote.type) {
            Type.NOTE -> bindNote(baseNote.body)
            Type.LIST -> bindList(baseNote.items, baseNote.count)
        }

        setDate(baseNote.timestamp)
        setColor(baseNote.color)
        setInfo(baseNote)

        binding.Title.text = baseNote.title
        // Una nota senza titolo prende il nome dalla prima riga: inutile ripeterla.
        val first = baseNote.body.lineSequence().first().trimStart('#', ' ')
        binding.Title.isVisible = baseNote.title.isNotEmpty() && (baseNote.type == Type.LIST || !first.startsWith(baseNote.title))

        Operations.bindLabels(binding.LabelGroup, baseNote.labels, bodySize)

    }

    private fun bindNote(body: String) {
        binding.LinearLayout.visibility = View.GONE

        binding.Note.text = Markdown.plain(body)
        binding.Note.isVisible = body.isNotEmpty()
    }

    private fun bindList(items: List<ListItem>, count: Int) {
        binding.Note.visibility = View.GONE

        if (items.isEmpty()) {
            binding.LinearLayout.visibility = View.GONE
        } else {
            binding.LinearLayout.visibility = View.VISIBLE

            val filteredList = items.take(maxItems)
            binding.LinearLayout.children.forEachIndexed { index, view ->
                if (view.id != R.id.ItemsRemaining) {
                    if (index < filteredList.size) {
                        val item = filteredList[index]
                        view as TextView
                        view.text = item.body
                        handleChecked(view, item.checked)
                        view.visibility = View.VISIBLE
                    } else view.visibility = View.GONE
                }
            }

            if (count > maxItems) {
                binding.ItemsRemaining.visibility = View.VISIBLE
                binding.ItemsRemaining.text = (count - maxItems).toString()
            } else binding.ItemsRemaining.visibility = View.GONE
        }
    }


    private fun setDate(timestamp: Long) {
        if (dateFormat != DateFormat.none) {
            binding.Date.visibility = View.VISIBLE
            val date = Date(timestamp)
            when (dateFormat) {
                DateFormat.relative -> binding.Date.text = DateUtils.getRelativeTimeSpanString(timestamp, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                DateFormat.absolute -> binding.Date.text = fullFormat.format(date)
            }
        } else binding.Date.visibility = View.GONE
    }

    private fun setColor(color: Color) {
        val context = binding.root.context

        if (color == Color.DEFAULT) {
            val stroke = ContextCompat.getColorStateList(context, R.color.chip_stroke)
            binding.root.setStrokeColor(stroke)
            binding.root.setCardBackgroundColor(0)
        } else {
            binding.root.strokeColor = 0
            val colorInt = Operations.extractColor(color, context)
            binding.root.setCardBackgroundColor(colorInt)
        }
    }

    /** Sottocartella, copie in conflitto, file che qui non si apre. */
    private fun setInfo(baseNote: BaseNote) {
        val context = binding.root.context
        val info = listOfNotNull(
            when (baseNote.problem) {
                Problem.NONE -> null
                Problem.TOO_BIG -> context.getString(R.string.problem_too_big_short)
                Problem.NOT_TEXT -> context.getString(R.string.problem_not_text_short)
            },
            context.getString(R.string.has_copies).takeIf { baseNote.copies > 0 },
            baseNote.place.ifEmpty { null },
        )
        binding.Info.isVisible = info.isNotEmpty()
        binding.Info.text = info.joinToString(" · ")
    }

    private fun handleChecked(textView: TextView, checked: Boolean) {
        if (checked) {
            textView.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.checkbox_16, 0, 0, 0)
        } else textView.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.checkbox_outline_16, 0, 0, 0)
    }
}