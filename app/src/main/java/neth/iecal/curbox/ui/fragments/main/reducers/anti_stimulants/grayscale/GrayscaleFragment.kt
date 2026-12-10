package neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.grayscale

import neth.iecal.curbox.ui.views.GhostAppsTip
import android.content.Intent
import android.content.pm.PackageManager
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
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.R
import neth.iecal.curbox.utils.GrayscaleControl
import neth.iecal.curbox.utils.ListedGroup
import neth.iecal.curbox.utils.ViewUtils
import neth.iecal.curbox.utils.WaitingChange
import neth.iecal.curbox.data.models.GrayscaleGroup
import neth.iecal.curbox.databinding.FragmentGrayscaleBinding
import neth.iecal.curbox.databinding.ItemGrayscaleGroupBinding
import neth.iecal.curbox.ui.activity.FragmentActivity
import neth.iecal.curbox.ui.fragments.main.usage.FixedViewAdapter
import neth.iecal.curbox.ui.views.WaitingChangeText
import neth.iecal.curbox.utils.PermissionUtils
import android.net.Uri

class GrayscaleFragment : Fragment() {

    companion object {
        const val FRAGMENT_ID = "grayscale_fragment"
    }

    private var _binding: FragmentGrayscaleBinding? = null
    private val binding get() = _binding!!

    private val viewModel: GrayscaleViewModel by activityViewModels()
    private lateinit var groupsAdapter: GrayscaleGroupAdapter

    private val shizukuPermissionListener =
        rikka.shizuku.Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == 1001 && grantResult == PackageManager.PERMISSION_GRANTED) {
                activity?.runOnUiThread {
                    if (BuildConfig.SUPPORTS_WRITE_SECURE_SETTINGS) {
                        grantSecureSettings()
                    } else if (_binding != null) {
                        checkGrayscalePermission()
                    }
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            rikka.shizuku.Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            rikka.shizuku.Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentGrayscaleBinding.inflate(inflater, container, false)
        
        binding.fabAddGroup.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", CreateGrayscaleGroupFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        binding.btnHelp.setOnClickListener {
            ViewUtils.showHelpPopup(it, getString(R.string.help_grayscale), "https://curbox.app/docs/reducers/grayscale/")
        }

        binding.rvGrayscaleGroups.layoutManager = LinearLayoutManager(requireContext())
        groupsAdapter = GrayscaleGroupAdapter()
        binding.rvGrayscaleGroups.adapter = ConcatAdapter(FixedViewAdapter.adSlot(requireContext()), groupsAdapter)
        
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.listedGroups.collectLatest { groups ->
                    if (groups.isEmpty()) {
                        binding.tvEmptyState.visibility = View.VISIBLE
                        binding.rvGrayscaleGroups.visibility = View.GONE
                    } else {
                        binding.tvEmptyState.visibility = View.GONE
                        binding.rvGrayscaleGroups.visibility = View.VISIBLE
                        groupsAdapter.submit(groups)
                    }
                }
            }
        }
    }

    inner class GrayscaleGroupAdapter : RecyclerView.Adapter<GrayscaleGroupAdapter.ViewHolder>() {

        private var groupList: List<ListedGroup<GrayscaleGroup>> = emptyList()

        @android.annotation.SuppressLint("NotifyDataSetChanged")
        fun submit(groups: List<ListedGroup<GrayscaleGroup>>) {
            groupList = groups
            notifyDataSetChanged()
        }

        inner class ViewHolder(val itemBinding: ItemGrayscaleGroupBinding) : RecyclerView.ViewHolder(itemBinding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val itemBinding = ItemGrayscaleGroupBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return ViewHolder(itemBinding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = groupList[position]
            val group = item.group
            holder.itemBinding.tvGroupName.text = group.groupName
            
            holder.itemBinding.tvGroupDetails.text = getString(
                if (group.excludeSelectedApps) R.string.group_details_all_apps_except else R.string.group_details_apps_only,
                group.packages.size
            )
            
            holder.itemBinding.switchActive.setOnCheckedChangeListener(null)
            holder.itemBinding.switchActive.isChecked = group.isActive
            holder.itemBinding.switchActive.setOnCheckedChangeListener { _, isChecked ->
                // The switch shows what works right now, so it only moves once the change is live.
                holder.itemBinding.switchActive.isChecked = group.isActive
                viewModel.setGroupActive(group.groupId, isChecked)
                if (isChecked) GhostAppsTip.showIfNeeded(this@GrayscaleFragment)
            }
            
            val changes = WaitingChangeText(requireContext())
            holder.itemBinding.waitingChange.show(item.waiting, changes.groupDetails(item, changes::grayscaleGroup)) {
                viewModel.undoWaitingChange(group.groupId)
            }

            holder.itemView.setOnClickListener {
                // A group that is about to be deleted has nothing left to edit.
                if (item.waiting?.effect == WaitingChange.Effect.DELETE) return@setOnClickListener
                val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                    putExtra("fragment", CreateGrayscaleGroupFragment.FRAGMENT_ID)
                    putExtra("group_id", group.groupId)
                }
                startActivity(intent)
            }
        }

        override fun getItemCount() = groupList.size
    }

    override fun onResume() {
        super.onResume()
        checkGrayscalePermission()
    }

    private fun checkGrayscalePermission() {
        // Grayscale always works through the gray overlay. This card only offers the
        // optional setups that give true grayscale, so hide it once one of them is ready.
        val context = requireContext()
        val hasFullGrayscale = GrayscaleControl.canUseSystemGrayscale(context) ||
            GrayscaleControl.shortcutToggleAction(context) != null
        binding.cardShizukuWarning.visibility = if (hasFullGrayscale) View.GONE else View.VISIBLE
        if (hasFullGrayscale) return

        binding.btnOpenAccessibility.setOnClickListener {
            try {
                startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        binding.btnActionShizuku.setOnClickListener {
            when {
                !PermissionUtils.isShizukuAvailable() -> {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/"))
                    startActivity(intent)
                }
                !PermissionUtils.hasShizukuPermission() -> {
                    try {
                        rikka.shizuku.Shizuku.requestPermission(1001)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
                else -> grantSecureSettings()
            }
        }
    }

    private fun grantSecureSettings() {
        val context = context ?: return
        GrayscaleControl.grantWriteSecureSettings(context) {
            activity?.runOnUiThread {
                if (_binding != null) checkGrayscalePermission()
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
