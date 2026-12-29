package com.omgodse.notally.widget

import android.app.Application
import android.content.Intent
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.omgodse.notally.R
import com.omgodse.notally.room.ListItem
import com.omgodse.notally.room.Type
import it.ortix.note.Repo
import it.ortix.note.core.MdDoc
import it.ortix.note.core.Problem
import it.ortix.note.data.RoomIndex
import it.ortix.note.ui.Markdown
import java.text.DateFormat

class WidgetFactory(private val app: Application, private val id: Long) : RemoteViewsService.RemoteViewsFactory {

    /** La nota intera, letta dall'indice. */
    private class Shown(val type: Type, val title: String, val timestamp: Long, val body: String, val items: List<ListItem>)

    private var baseNote: Shown? = null

    override fun onCreate() {}

    override fun onDestroy() {}


    override fun getCount(): Int {
        val copy = baseNote
        return if (copy != null) {
            when (copy.type) {
                Type.NOTE -> 1
                Type.LIST -> 1 + copy.items.size
            }
        } else 0
    }

    override fun onDataSetChanged() {
        baseNote = Repo.getNow(id)?.takeIf { !it.trashed && !it.purge && it.problem == Problem.NONE }?.let { rec ->
            val doc = MdDoc.parse(rec.text)
            val row = RoomIndex.row(rec, doc)
            Shown(row.type, row.title, row.timestamp, if (doc.isList) "" else doc.text.take(5000), doc.tasks.map { ListItem(it.body, it.checked) })
        }
    }

    override fun getViewAt(position: Int): RemoteViews {
        val copy = baseNote
        // La nota può essere cambiata tra il conteggio e questa riga.
        if (copy == null || (copy.type == Type.LIST && position > copy.items.size)) return RemoteViews(app.packageName, R.layout.widget_note)

        return when (copy.type) {
            Type.NOTE -> getNoteView(copy)
            Type.LIST -> {
                if (position > 0) {
                    getListItemView(position - 1, copy)
                } else getListHeaderView(copy)
            }
        }
    }


    private fun getNoteView(note: Shown): RemoteViews {
        val view = RemoteViews(app.packageName, R.layout.widget_note)

        if (note.title.isNotEmpty()) {
            view.setTextViewText(R.id.Title, note.title)
            view.setViewVisibility(R.id.Title, View.VISIBLE)
        } else view.setViewVisibility(R.id.Title, View.GONE)

        val formatter = DateFormat.getDateInstance(DateFormat.FULL)
        val date = formatter.format(note.timestamp)
        view.setTextViewText(R.id.Date, date)

        if (note.body.isNotEmpty()) {
            view.setTextViewText(R.id.Note, Markdown.plain(note.body))
            view.setViewVisibility(R.id.Note, View.VISIBLE)
        } else view.setViewVisibility(R.id.Note, View.GONE)

        val intent = Intent(WidgetProvider.ACTION_OPEN_NOTE)
        view.setOnClickFillInIntent(R.id.LinearLayout, intent)

        return view
    }


    private fun getListHeaderView(list: Shown): RemoteViews {
        val view = RemoteViews(app.packageName, R.layout.widget_list_header)

        if (list.title.isNotEmpty()) {
            view.setTextViewText(R.id.Title, list.title)
            view.setViewVisibility(R.id.Title, View.VISIBLE)
        } else view.setViewVisibility(R.id.Title, View.GONE)

        val formatter = DateFormat.getDateInstance(DateFormat.FULL)
        val date = formatter.format(list.timestamp)
        view.setTextViewText(R.id.Date, date)

        val intent = Intent(WidgetProvider.ACTION_OPEN_LIST)
        view.setOnClickFillInIntent(R.id.LinearLayout, intent)

        return view
    }

    private fun getListItemView(index: Int, list: Shown): RemoteViews {
        val view = RemoteViews(app.packageName, R.layout.widget_list_item)

        val item = list.items[index]
        view.setTextViewText(R.id.CheckBox, item.body)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            view.setCompoundButtonChecked(R.id.CheckBox, item.checked)
            val intent = Intent(WidgetProvider.ACTION_CHECKED_CHANGED)
            intent.putExtra(WidgetProvider.EXTRA_POSITION, index)
            intent.putExtra(WidgetProvider.EXTRA_BODY, item.body)
            val response = RemoteViews.RemoteResponse.fromFillInIntent(intent)
            view.setOnCheckedChangeResponse(R.id.CheckBox, response)
        } else {
            val intent = Intent(WidgetProvider.ACTION_OPEN_LIST)
            if (item.checked) {
                view.setTextViewCompoundDrawablesRelative(R.id.CheckBox, R.drawable.checkbox_fill, 0, 0, 0)
            } else view.setTextViewCompoundDrawablesRelative(R.id.CheckBox, R.drawable.checkbox_outline, 0, 0, 0)
            view.setOnClickFillInIntent(R.id.CheckBox, intent)
        }

        return view
    }


    override fun getViewTypeCount() = 3

    override fun hasStableIds(): Boolean {
        return false
    }

    override fun getLoadingView(): RemoteViews? {
        return null
    }

    override fun getItemId(position: Int): Long {
        return 1
    }
}