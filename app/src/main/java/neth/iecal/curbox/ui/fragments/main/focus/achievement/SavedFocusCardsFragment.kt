package neth.iecal.curbox.ui.fragments.main.focus.achievement

import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.databinding.FragmentSavedFocusCardsBinding
import neth.iecal.curbox.databinding.ItemSavedFocusCardBinding

/** The focus cards the user saved, newest first. Tapping one opens it to watch, share, or delete. */
class SavedFocusCardsFragment : Fragment() {

    private var _binding: FragmentSavedFocusCardsBinding? = null
    private val binding get() = _binding!!
    private val adapter = CardsAdapter()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentSavedFocusCardsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.toolbar.setNavigationOnClickListener { parentFragmentManager.popBackStack() }
        binding.cards.layoutManager = GridLayoutManager(requireContext(), COLUMNS)
        binding.cards.adapter = adapter
        reload()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    fun reload() {
        val context = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val cards = withContext(Dispatchers.IO) { SavedFocusCards.list(context) }
            val b = _binding ?: return@launch
            adapter.submit(cards)
            b.empty.visibility = if (cards.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private inner class CardsAdapter : RecyclerView.Adapter<CardsAdapter.Holder>() {
        private var cards = emptyList<SavedFocusCards.SavedCard>()

        inner class Holder(val binding: ItemSavedFocusCardBinding) : RecyclerView.ViewHolder(binding.root)

        @android.annotation.SuppressLint("NotifyDataSetChanged")
        fun submit(list: List<SavedFocusCards.SavedCard>) {
            cards = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemSavedFocusCardBinding.inflate(layoutInflater, parent, false))

        override fun getItemCount() = cards.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val card = cards[position]
            val item = holder.binding
            item.thumb.setImageDrawable(null)
            item.thumb.tag = card.id
            item.videoBadge.visibility = if (card.isVideo) View.VISIBLE else View.GONE
            item.root.setOnClickListener {
                SavedFocusCardDialog.newInstance(card.id).show(childFragmentManager, SavedFocusCardDialog.TAG)
            }
            viewLifecycleOwner.lifecycleScope.launch {
                val bitmap = withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(card.thumb.path) }.getOrNull() }
                // The holder may show another card by now.
                if (item.thumb.tag == card.id) item.thumb.setImageBitmap(bitmap)
            }
        }
    }

    private companion object {
        const val COLUMNS = 2
    }
}
