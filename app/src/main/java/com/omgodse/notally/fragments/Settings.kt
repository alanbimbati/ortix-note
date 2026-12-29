package com.omgodse.notally.fragments

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.omgodse.notally.BuildConfig
import com.omgodse.notally.R
import it.ortix.note.ui.FolderSection
import com.omgodse.notally.databinding.FragmentSettingsBinding
import com.omgodse.notally.databinding.PreferenceBinding
import com.omgodse.notally.databinding.PreferenceSeekbarBinding
import com.omgodse.notally.preferences.*
import com.omgodse.notally.viewmodels.BaseNoteModel

class Settings : Fragment() {

    private val model: BaseNoteModel by activityViewModels()
    private val folder = FolderSection(this)
    private var advancedOpen = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        advancedOpen = savedInstanceState?.getBoolean(ADVANCED_OPEN) == true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(ADVANCED_OPEN, advancedOpen)
    }

    private fun showAdvanced(binding: FragmentSettingsBinding) {
        binding.AdvancedContent.isVisible = advancedOpen
        binding.AdvancedValue.setText(if (advancedOpen) R.string.advanced_close else R.string.advanced_summary)
    }

    private fun setupBinding(binding: FragmentSettingsBinding) {
        model.preferences.view.observe(viewLifecycleOwner) { value ->
            binding.View.setup(View, value)
        }

        model.preferences.theme.observe(viewLifecycleOwner) { value ->
            binding.Theme.setup(Theme, value)
        }

        model.preferences.dateFormat.observe(viewLifecycleOwner) { value ->
            binding.DateFormat.setup(DateFormat, value)
        }

        model.preferences.textSize.observe(viewLifecycleOwner) { value ->
            binding.TextSize.setup(TextSize, value)
        }


        binding.MaxItems.setup(MaxItems, model.preferences.maxItems)

        binding.MaxLines.setup(MaxLines, model.preferences.maxLines)

        binding.MaxTitle.setup(MaxTitle, model.preferences.maxTitle)


        folder.bind(binding.FolderSection, binding.FolderAdvanced)

        showAdvanced(binding)
        binding.Advanced.setOnClickListener {
            advancedOpen = !advancedOpen
            showAdvanced(binding)
        }

        binding.Version.text = getString(R.string.about_text, BuildConfig.VERSION_NAME)

        binding.Origin.setOnClickListener {
            openLink("https://github.com/OmGodse/Notally")
        }

        binding.License.setOnClickListener {
            openLink("https://www.gnu.org/licenses/gpl-3.0.html")
        }

        binding.Contributors.setOnClickListener {
            openLink("https://github.com/OmGodse/Notally/blob/master/CONTRIBUTORS.md")
        }

        binding.Libraries.setOnClickListener {
            displayLibraries()
        }

    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val binding = FragmentSettingsBinding.inflate(inflater)
        setupBinding(binding)
        return binding.root
    }


    private fun displayLibraries() {
        val libraries = arrayOf("Material Components for Android", "AndroidX (Room, Navigation)", "Kotlin, kotlinx.coroutines")
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.libraries)
            .setItems(libraries) { _, which ->
                when (which) {
                    0 -> openLink("https://github.com/material-components/material-components-android")
                    1 -> openLink("https://github.com/androidx/androidx")
                    2 -> openLink("https://github.com/Kotlin/kotlinx.coroutines")
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun PreferenceBinding.setup(info: ListInfo, value: String) {
        Title.setText(info.title)

        val entries = info.getEntries(requireContext())
        val entryValues = info.getEntryValues()

        val checked = entryValues.indexOf(value)
        val displayValue = entries[checked]

        Value.text = displayValue

        root.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(info.title)
                .setSingleChoiceItems(entries, checked) { dialog, which ->
                    dialog.cancel()
                    val newValue = entryValues[which]
                    model.savePreference(info, newValue)
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun PreferenceSeekbarBinding.setup(info: SeekbarInfo, initialValue: Int) {
        Title.setText(info.title)

        Slider.valueTo = info.max.toFloat()
        Slider.valueFrom = info.min.toFloat()

        Slider.value = initialValue.toFloat()

        Slider.addOnChangeListener { _, value, _ ->
            model.savePreference(info, value.toInt())
        }
    }


    private companion object {
        const val ADVANCED_OPEN = "advanced_open"
    }

    private fun openLink(link: String) {
        val uri = Uri.parse(link)
        val intent = Intent(Intent.ACTION_VIEW, uri)
        try {
            startActivity(intent)
        } catch (exception: ActivityNotFoundException) {
            Toast.makeText(requireContext(), R.string.install_a_browser, Toast.LENGTH_LONG).show()
        }
    }
}
