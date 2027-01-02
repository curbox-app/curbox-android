package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.WebsiteListRef
import neth.iecal.curbox.databinding.FragmentGroupWebsitesBinding
import neth.iecal.curbox.utils.KeywordFileCodec
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.text.NumberFormat

/** Edits the websites and keywords of the app group being created or edited. */
class GroupWebsitesFragment : Fragment() {

    companion object {
        private const val FILE_BUFFER_SIZE = 64 * 1024
        private const val KEYWORD_LIST_URL = "https://github.com/curbox-app/website_packs"
        private const val ARG_TYPED_ONLY = "typed_only"

        /** With [typedOnly], websites can only be typed in, for groups that can't hold a list from a file. */
        fun newInstance(typedOnly: Boolean) = GroupWebsitesFragment().apply {
            arguments = Bundle().apply { putBoolean(ARG_TYPED_ONLY, typedOnly) }
        }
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
        if (arguments?.getBoolean(ARG_TYPED_ONLY) == true) {
            binding.btnImport.visibility = View.GONE
            binding.btnExport.visibility = View.GONE
            binding.btnDownloadList.visibility = View.GONE
        }
        binding.btnImport.setOnClickListener { importLauncher.launch("text/plain") }
        binding.btnExport.setOnClickListener { exportLauncher.launch("websites.txt") }
        binding.btnDownloadList.setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(KEYWORD_LIST_URL)))
        }
        binding.fabDone.setOnClickListener { parentFragmentManager.popBackStack() }
    }

    private fun addTypedKeyword() {
        val keyword = binding.etKeyword.text.toString().trim()
        if (keyword.isNotEmpty() && viewModel.selectedKeywords.add(keyword)) {
            updateKeywordsList()
            binding.etKeyword.setText("")
        }
    }

    // An imported file becomes one list, kept outside settings. See WebsiteLists.
    private fun importKeywordsFromFile(uri: Uri) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val context = requireContext()
                val websites = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { inputStream ->
                        BufferedReader(
                            InputStreamReader(inputStream, Charsets.UTF_8),
                            FILE_BUFFER_SIZE
                        ).use { reader ->
                            KeywordFileCodec.readNewKeywords(reader, emptySet())
                        }
                    } ?: throw IllegalStateException("Unable to open keyword file")
                }
                val name = withContext(Dispatchers.IO) { fileName(uri) }
                    ?: getString(R.string.website_list_unnamed)
                val list = if (websites.isEmpty()) null else viewModel.importWebsiteList(name, websites)

                if (list != null && viewModel.websiteLists.none { it.id == list.id }) {
                    viewModel.websiteLists.add(list)
                    updateKeywordsList()
                    Toast.makeText(context, getString(R.string.keyword_imported_count, list.count), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, R.string.keyword_no_new_import, Toast.LENGTH_SHORT).show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(requireContext(), R.string.keyword_import_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun fileName(uri: Uri): String? = runCatching {
        requireContext().contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()?.takeIf(String::isNotBlank)

    private fun exportKeywordsToFile(uri: Uri) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val keywords = viewModel.allEditedWebsites()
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
        keywordAdapter.submitList(
            viewModel.websiteLists.map(Row::ImportedList) + viewModel.selectedKeywords.map(Row::Keyword)
        )
    }

    private sealed interface Row {
        data class ImportedList(val list: WebsiteListRef) : Row
        data class Keyword(val keyword: String) : Row
    }

    private inner class KeywordAdapter : RecyclerView.Adapter<KeywordAdapter.ViewHolder>() {
        private var items = listOf<Row>()

        fun submitList(newItems: List<Row>) {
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
            holder.tvKeyword.text = when (val row = items[position]) {
                is Row.ImportedList -> resources.getQuantityString(
                    R.plurals.website_list_row,
                    row.list.count,
                    row.list.name,
                    NumberFormat.getIntegerInstance().format(row.list.count)
                )
                is Row.Keyword -> row.keyword
            }
            holder.btnRemove.setOnClickListener {
                val currentPos = holder.adapterPosition
                if (currentPos != RecyclerView.NO_POSITION) {
                    when (val row = items[currentPos]) {
                        is Row.ImportedList -> viewModel.websiteLists.remove(row.list)
                        is Row.Keyword -> viewModel.selectedKeywords.remove(row.keyword)
                    }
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
