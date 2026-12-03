package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.FragmentGroupWebsitesBinding
import neth.iecal.curbox.utils.KeywordFileCodec
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/** Edits the websites and keywords of the app group being created or edited. */
class GroupWebsitesFragment : Fragment() {

    companion object {
        private const val FILE_BUFFER_SIZE = 64 * 1024
        private const val KEYWORD_LIST_URL = "https://github.com/curbox-app/website_packs"
    }

    private var _binding: FragmentGroupWebsitesBinding? = null
    private val binding get() = _binding!!

    private val viewModel: AppBlockerSettingViewModel by activityViewModels()
    private val keywordAdapter = KeywordAdapter()

    private val importLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let { importKeywordsFromFile(it) }
    }

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri: Uri? ->
        uri?.let { exportKeywordsToFile(it) }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentGroupWebsitesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.rvKeywords.adapter = keywordAdapter
        updateKeywordsList()

        binding.btnAddKeyword.setOnClickListener { addTypedKeyword() }
        binding.etKeyword.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
            addTypedKeyword()
            true
        }
        binding.btnMoreOptions.setOnClickListener { showMoreOptions(it) }
        binding.fabDone.setOnClickListener { parentFragmentManager.popBackStack() }
    }

    private fun addTypedKeyword() {
        val keyword = binding.etKeyword.text.toString().trim()
        if (keyword.isNotEmpty() && viewModel.selectedKeywords.add(keyword)) {
            updateKeywordsList()
            binding.etKeyword.setText("")
        }
    }

    private fun showMoreOptions(anchor: View) {
        val popup = PopupMenu(requireContext(), anchor)
        popup.menuInflater.inflate(R.menu.menu_keyword_group_options, popup.menu)
        popup.menu.findItem(R.id.action_delete)?.isVisible = false

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_import -> {
                    importLauncher.launch("text/plain")
                    true
                }
                R.id.action_export -> {
                    exportLauncher.launch("websites.txt")
                    true
                }
                R.id.action_download -> {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(KEYWORD_LIST_URL)))
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun importKeywordsFromFile(uri: Uri) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val existingKeywords = viewModel.selectedKeywords.toHashSet()
                val newKeywords = withContext(Dispatchers.IO) {
                    requireContext().contentResolver.openInputStream(uri)?.use { inputStream ->
                        BufferedReader(
                            InputStreamReader(inputStream, Charsets.UTF_8),
                            FILE_BUFFER_SIZE
                        ).use { reader ->
                            KeywordFileCodec.readNewKeywords(reader, existingKeywords)
                        }
                    } ?: throw IllegalStateException("Unable to open keyword file")
                }

                val addedCount = newKeywords.count { viewModel.selectedKeywords.add(it) }
                if (addedCount > 0) {
                    updateKeywordsList()
                    Toast.makeText(requireContext(), getString(R.string.keyword_imported_count, addedCount), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(requireContext(), R.string.keyword_no_new_import, Toast.LENGTH_SHORT).show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(requireContext(), R.string.keyword_import_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun exportKeywordsToFile(uri: Uri) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val keywords = viewModel.selectedKeywords.toList()
                withContext(Dispatchers.IO) {
                    requireContext().contentResolver.openOutputStream(uri)?.use { outputStream ->
                        BufferedWriter(
                            OutputStreamWriter(outputStream, Charsets.UTF_8),
                            FILE_BUFFER_SIZE
                        ).use { writer ->
                            KeywordFileCodec.writeKeywords(writer, keywords)
                        }
                    } ?: throw IllegalStateException("Unable to open keyword file")
                }
                Toast.makeText(requireContext(), R.string.keyword_export_success, Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(requireContext(), R.string.keyword_export_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun updateKeywordsList() {
        keywordAdapter.submitList(viewModel.selectedKeywords.toList())
    }

    inner class KeywordAdapter : RecyclerView.Adapter<KeywordAdapter.ViewHolder>() {
        private var items = listOf<String>()

        fun submitList(newItems: List<String>) {
            items = newItems
            notifyDataSetChanged()
        }

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val tvKeyword: TextView = view.findViewById(R.id.tv_keyword)
            val btnRemove: ImageButton = view.findViewById(R.id.btn_remove)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_keyword, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.tvKeyword.text = items[position]
            holder.btnRemove.setOnClickListener {
                val currentPos = holder.adapterPosition
                if (currentPos != RecyclerView.NO_POSITION) {
                    viewModel.selectedKeywords.remove(items[currentPos])
                    updateKeywordsList()
                }
            }
        }

        override fun getItemCount() = items.size
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
