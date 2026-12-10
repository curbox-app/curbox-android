package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.autodnd

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.utils.ListedGroup
import neth.iecal.curbox.utils.ViewUtils
import neth.iecal.curbox.utils.WaitingChange
import neth.iecal.curbox.data.models.AutoDndGroup
import neth.iecal.curbox.databinding.FragmentAutodndBinding
import neth.iecal.curbox.databinding.ItemAutodndGroupBinding
import neth.iecal.curbox.ui.fragments.main.usage.FixedViewAdapter
import neth.iecal.curbox.ui.views.WaitingChangeText

class AutoDndFragment : Fragment() {

    companion object {
        const val FRAGMENT_ID = "autodnd_fragment"
    }

    private var _binding: FragmentAutodndBinding? = null
    private val binding get() = _binding!!

    private val viewModel: AutoDndViewModel by activityViewModels()
    private lateinit var groupsAdapter: AutoDndGroupAdapter

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAutodndBinding.inflate(inflater, container, false)
        
        binding.fabAddGroup.setOnClickListener {
            val intent = Intent(requireContext(), neth.iecal.curbox.ui.activity.FragmentActivity::class.java).apply {
                putExtra("fragment", CreateAutoDndGroupFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        binding.btnHelp.setOnClickListener {
            ViewUtils.showHelpPopup(it, getString(R.string.autodnd_help_popup), "https://curbox.app/docs/reducers/auto-dnd/")
        }

        binding.rvAutodndGroups.layoutManager = LinearLayoutManager(requireContext())
        groupsAdapter = AutoDndGroupAdapter()
        binding.rvAutodndGroups.adapter = ConcatAdapter(FixedViewAdapter.adSlot(requireContext()), groupsAdapter)
        
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.listedGroups.collectLatest { groups ->
                    if (groups.isEmpty()) {
                        binding.tvEmptyState.visibility = View.VISIBLE
                        binding.rvAutodndGroups.visibility = View.GONE
                    } else {
                        binding.tvEmptyState.visibility = View.GONE
                        binding.rvAutodndGroups.visibility = View.VISIBLE
                        groupsAdapter.submit(groups)
                    }
                }
            }
        }
    }

    inner class AutoDndGroupAdapter : RecyclerView.Adapter<AutoDndGroupAdapter.ViewHolder>() {

        private var groupList: List<ListedGroup<AutoDndGroup>> = emptyList()

        @android.annotation.SuppressLint("NotifyDataSetChanged")
        fun submit(groups: List<ListedGroup<AutoDndGroup>>) {
            groupList = groups
            notifyDataSetChanged()
        }

        inner class ViewHolder(val itemBinding: ItemAutodndGroupBinding) : RecyclerView.ViewHolder(itemBinding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val itemBinding = ItemAutodndGroupBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return ViewHolder(itemBinding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = groupList[position]
            val group = item.group
            holder.itemBinding.tvGroupName.text = group.groupName
            
            holder.itemBinding.tvGroupDetails.text = getString(R.string.autodnd_scheduled)
            
            val changes = WaitingChangeText(requireContext())
            holder.itemBinding.waitingChange.show(item.waiting, changes.groupDetails(item, changes::autoDndGroup)) {
                viewModel.undoWaitingChange(group.groupId)
            }

            holder.itemView.setOnClickListener {
                // A group that is about to be deleted has nothing left to edit.
                if (item.waiting?.effect == WaitingChange.Effect.DELETE) return@setOnClickListener
                val intent = Intent(requireContext(), neth.iecal.curbox.ui.activity.FragmentActivity::class.java).apply {
                    putExtra("fragment", CreateAutoDndGroupFragment.FRAGMENT_ID)
                    putExtra("group_id", group.groupId)
                }
                startActivity(intent)
            }
        }

        override fun getItemCount() = groupList.size
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
