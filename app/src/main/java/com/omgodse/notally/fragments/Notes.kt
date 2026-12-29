package com.omgodse.notally.fragments

import android.os.Bundle
import android.view.Menu
import android.view.View
import it.ortix.note.Repo
import it.ortix.note.ui.FolderPicker
import it.ortix.note.ui.show
import android.view.MenuInflater
import androidx.navigation.fragment.findNavController
import com.omgodse.notally.R
import com.omgodse.notally.miscellaneous.add

class Notes : NotallyFragment() {

    private val picker = FolderPicker(this)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        Repo.status.observe(viewLifecycleOwner) { status -> binding?.Banner?.show(status, this, picker) }
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        menu.add(R.string.search, R.drawable.search) { findNavController().navigate(R.id.NotesToSearch) }
    }


    override fun getObservable() = model.baseNotes

    override fun getBackground() = R.drawable.notebook
}