package com.omgodse.notally.activities

import android.view.Menu
import android.view.inputmethod.InputMethodManager
import com.omgodse.notally.R
import com.omgodse.notally.miscellaneous.setOnNextAction
import com.omgodse.notally.recyclerview.ListItemListener
import com.omgodse.notally.recyclerview.adapter.MakeListAdapter
import com.omgodse.notally.recyclerview.viewholder.MakeListVH
import com.omgodse.notally.room.ListItem
import com.omgodse.notally.room.Type

class MakeList : NotallyActivity(Type.LIST) {

    private lateinit var adapter: MakeListAdapter

    override fun configureUI() {
        binding.EnterTitle.setOnNextAction {
            moveToNext(-1)
        }

        if (model.isNewNote) {
            if (model.items.isEmpty()) {
                addListItem()
            }
        }
    }


    override fun dictated(text: String) {
        val new = text.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        while (model.items.isNotEmpty() && model.items.last().let { it.body.isBlank() && it.src < 0 }) {
            model.items.removeAt(model.items.lastIndex)
            adapter.notifyItemRemoved(model.items.size)
        }
        new.forEach { model.items.add(ListItem(it, false)) }
        adapter.notifyItemRangeInserted(model.items.size - new.size, new.size)
        changed()
    }

    override fun refreshItems() = adapter.notifyDataSetChanged()

    override fun addToMenu(menu: Menu) {
        menu.add(R.string.uncheck_all).setOnMenuItemClickListener {
            model.items.forEach { it.checked = false }
            refreshItems()
            changed()
            true
        }
        menu.add(R.string.delete_checked).setOnMenuItemClickListener {
            model.items.removeAll { it.checked }
            refreshItems()
            changed()
            true
        }
    }

    override fun setupListeners() {
        super.setupListeners()
        binding.AddItem.setOnClickListener {
            addListItem()
        }
    }

    override fun setStateFromModel() {
        super.setStateFromModel()
        val elevation = resources.displayMetrics.density * 2

        adapter = MakeListAdapter(model.textSize, elevation, model.items, object : ListItemListener {

            override fun delete(position: Int) {
                model.items.removeAt(position)
                adapter.notifyItemRemoved(position)
                changed()
            }

            override fun moveToNext(position: Int) {
                this@MakeList.moveToNext(position)
            }

            override fun textChanged(position: Int, text: String) {
                if (model.items[position].body != text) changed()
                model.items[position].body = text
            }

            override fun checkedChanged(position: Int, checked: Boolean) {
                if (model.items[position].checked != checked) changed()
                model.items[position].checked = checked
            }
        })

        binding.RecyclerView.adapter = adapter
    }


    private fun addListItem() {
        val position = model.items.size
        val listItem = ListItem(String(), false)
        model.items.add(listItem)
        adapter.notifyItemInserted(position)
        val inputManager = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        binding.RecyclerView.post {
            val viewHolder = binding.RecyclerView.findViewHolderForAdapterPosition(position) as MakeListVH?
            if (viewHolder != null) {
                viewHolder.binding.EditText.requestFocus()
                inputManager.showSoftInput(viewHolder.binding.EditText, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun moveToNext(currentPosition: Int) {
        val viewHolder = binding.RecyclerView.findViewHolderForAdapterPosition(currentPosition + 1) as MakeListVH?
        if (viewHolder != null) {
            if (viewHolder.binding.CheckBox.isChecked) {
                moveToNext(currentPosition + 1)
            } else viewHolder.binding.EditText.requestFocus()
        } else addListItem()
    }
}