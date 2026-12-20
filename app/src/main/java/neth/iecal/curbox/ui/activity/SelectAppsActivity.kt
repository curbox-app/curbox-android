package neth.iecal.curbox.ui.activity

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.os.Bundle
import android.os.Process
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.SearchView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.ActivitySelectAppsBinding
import neth.iecal.curbox.databinding.DialogAddKeywordBinding
import neth.iecal.curbox.utils.AntiUninstallBridge
import neth.iecal.curbox.utils.DataStoreManager

class SelectAppsActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ALLOW_CURBOX = "ALLOW_CURBOX"
        const val EXTRA_AUTO_ADD_NEW_APPS = "AUTO_ADD_NEW_APPS"
        private const val VIEW_APP = 0
        private const val VIEW_NEW_INSTALLS = 1
    }

    private lateinit var binding: ActivitySelectAppsBinding
    private lateinit var selectedAppList: HashSet<String>

    private var appItemList: MutableList<AppItem> = mutableListOf()
    private var appsAdapter: ApplicationAdapter? = null
    private var loadJob: Job? = null
    private var newInstallsChecked: Boolean? = null
    private var showAllApps = false
    // Packages added by "Show all apps" that the normal launcher list doesn't contain.
    private val extraPackages = hashSetOf<String>()
    private var searchQuery = ""

    // Unified list of (groupName -> packages) from all blocker types
    private var allGroups: List<Pair<String, Set<String>>> = emptyList()
    private val dataStoreManager by lazy { DataStoreManager(this) }
    @SuppressLint("NotifyDataSetChanged")

    /**
     * list of packages that wont be showed in the selection screen
     */
    private var ignoredApps = hashSetOf<String>()
    //change selectAll's text from "Select all" to "Clear all" and vice-versa
    private var allAppsSelected = false
    private fun updateSelectAllButton() {

        val adapter = appsAdapter

        // Check if every app currently in the adapter's list is present in selectedAppList
        allAppsSelected = adapter?.apps?.all { appItem ->
            selectedAppList.contains(appItem.packageName)
        } == true

        if (allAppsSelected) {
            binding.selectAll.text = getString(R.string.clear_all)
            allAppsSelected = true
        } else {
            binding.selectAll.text = getString(R.string.select_all)
            allAppsSelected = false
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySelectAppsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, windowInsets ->
            val systemBars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            val safeInsets = Insets.max(systemBars, ime)

            view.setPadding(
                safeInsets.left,
                safeInsets.top,
                safeInsets.right,
                safeInsets.bottom
            )
            windowInsets
        }
        selectedAppList =
            intent.getStringArrayListExtra("PRE_SELECTED_APPS")?.toHashSet() ?: HashSet()

        ignoredApps = intent.getStringArrayListExtra("IGNORED_APPS")?.toHashSet() ?: HashSet()
        if (!intent.getBooleanExtra(EXTRA_ALLOW_CURBOX, false)) {
            ignoredApps.add(packageName)
        }
        // Curbox never restricts it, so picking it would do nothing.
        if (AntiUninstallBridge.isDeviceOwner(this)) ignoredApps.add(AntiUninstallBridge.PACKAGE)

        Log.d("pre-selected-apps", selectedAppList.toString())

        binding.selectAppsMagic.visibility = if (
            intent.getBooleanExtra("ALLOW_CUSTOM_APPS", true)
        ) View.VISIBLE else View.GONE

        binding.appList.layoutManager = LinearLayoutManager(this)

        binding.selectAppsMagic.setOnClickListener {
            lifecycleScope.launch {
                // The categories come from the list of apps.
                loadJob?.join()
                val settings = dataStoreManager.settings.first()
                allGroups = buildList {
                    settings.blockedAppGroups.forEach { add(it.name to it.selectedPackages.toSet()) }
                    settings.manualFocusGroups.forEach { add(it.groupName to it.packages) }
                    settings.grayscaleGroups.forEach { add(it.groupName to it.packages) }
                }

                val popupMenu = PopupMenu(this@SelectAppsActivity, binding.selectAppsMagic)

                val categoriesMap = mapOf(
                    ApplicationInfo.CATEGORY_AUDIO to getString(R.string.app_category_audio),
                    ApplicationInfo.CATEGORY_GAME to getString(R.string.app_category_games),
                    ApplicationInfo.CATEGORY_IMAGE to getString(R.string.app_category_images),
                    ApplicationInfo.CATEGORY_MAPS to getString(R.string.app_category_maps),
                    ApplicationInfo.CATEGORY_NEWS to getString(R.string.app_category_news),
                    ApplicationInfo.CATEGORY_PRODUCTIVITY to getString(R.string.app_category_productivity),
                    ApplicationInfo.CATEGORY_SOCIAL to getString(R.string.app_category_social),
                    ApplicationInfo.CATEGORY_VIDEO to getString(R.string.app_category_video),
                    ApplicationInfo.CATEGORY_UNDEFINED to getString(R.string.app_category_undefined)
                )

                val availableCategories = appItemList.mapNotNull { it.appInfo?.category }.toSet().sorted()

                availableCategories.forEach { category ->
                    val categoryName = categoriesMap[category] ?: getString(R.string.select_apps_category_fallback, category)
                    val title = getString(R.string.select_apps_auto_select, categoryName)
                    popupMenu.menu.add(0, category, 0, title)
                }

                popupMenu.menu.add(0, 1000, 0, getString(R.string.select_apps_add_custom_menu))
                if (!intent.hasExtra("APP_LIST")) {
                    popupMenu.menu.add(0, 1001, 0, getString(R.string.select_apps_show_all))
                        .setCheckable(true)
                        .isChecked = showAllApps
                }

                if (allGroups.isNotEmpty()) {
                    popupMenu.menu.add(0, 1999, 0, getString(R.string.select_apps_import_from_group)).isEnabled = false
                    allGroups.forEachIndexed { index, (name, _) ->
                        popupMenu.menu.add(0, 2000 + index, 0, name)
                    }
                }

                popupMenu.setOnMenuItemClickListener { menuItem ->
                    when {
                        menuItem.itemId == 1000 -> {
                            makeAddCustomPackageDialog()
                            true
                        }
                        menuItem.itemId == 1001 -> {
                            setShowAllApps(!showAllApps)
                            true
                        }
                        menuItem.itemId >= 2000 -> {
                            val packages = allGroups.getOrNull(menuItem.itemId - 2000)?.second
                            if (packages != null) {
                                selectedAppList.addAll(packages)
                                val slist = sortSelectedItemsToTop(appItemList)
                                appsAdapter?.updateData(slist)
                                updateSelectAllButton()
                            }
                            true
                        }
                        else -> {
                            val categoryToSelect = menuItem.itemId
                            appItemList.forEach { item ->
                                if (item.appInfo?.category == categoryToSelect) {
                                    selectedAppList.add(item.packageName)
                                }
                            }
                            val slist = sortSelectedItemsToTop(appItemList)
                            appsAdapter?.updateData(slist)
                            updateSelectAllButton()
                            true
                        }
                    }
                }
                popupMenu.show()
            }
        }

        //manages the behaviour of the select all button
        binding.selectAll.setOnClickListener {
            if (loadJob?.isActive == true) return@setOnClickListener
            val currentListAdapter = appsAdapter
            currentListAdapter?.let { adapter ->
                adapter.apps.forEach { appItem ->
                    if(allAppsSelected) {
                        selectedAppList.remove(appItem.packageName)
                    }
                    else {
                        selectedAppList.add(appItem.packageName)
                    }
                }
                adapter.notifyDataSetChanged() // To update checkboxes
            }
            updateSelectAllButton()
        }

        binding.confirmSelection.setOnClickListener {
            val selectedAppsArrayList = ArrayList(selectedAppList)
            val resultIntent = intent.apply {
                putStringArrayListExtra("SELECTED_APPS", selectedAppsArrayList)
                newInstallsChecked?.let { putExtra(EXTRA_AUTO_ADD_NEW_APPS, it) }
            }
            setResult(RESULT_OK, resultIntent)
            finish()
        }

        binding.appList.layoutManager = LinearLayoutManager(this)
        if (intent.hasExtra(EXTRA_AUTO_ADD_NEW_APPS)) {
            newInstallsChecked = intent.getBooleanExtra(EXTRA_AUTO_ADD_NEW_APPS, false)
        }
        val adapter = ApplicationAdapter(emptyList(), selectedAppList).also { appsAdapter = it }
        binding.appList.adapter = adapter

        binding.searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                return false
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                searchQuery = newText?.trim() ?: ""
                refreshVisibleApps()
                return true
            }
        })
        loadApps()
    }

    /** Reading an app's name opens its resources, so a phone with many apps takes seconds. */
    private fun loadApps() {
        val appList = if (intent.hasExtra("APP_LIST")) intent.getStringArrayListExtra("APP_LIST").orEmpty() else null
        val selected = selectedAppList.toSet()
        val ignored = ignoredApps.toSet()
        binding.loading.show()
        loadJob = lifecycleScope.launch {
            val apps = withContext(Dispatchers.IO) {
                if (appList != null) listedApps(appList, selected) else launcherApps(selected, ignored)
            }
            appItemList.addAll(apps)
            binding.loading.hide()
            refreshVisibleApps()
        }
    }

    private fun listedApps(packages: List<String>, selected: Set<String>): List<AppItem> {
        val apps = mutableListOf<AppItem>()
        packages.forEach { packageName ->
            try {
                val appInfo = packageManager.getApplicationInfo(packageName, 0)
                apps.add(AppItem(packageName, appInfo, appInfo.loadLabel(packageManager).toString()))
            } catch (e: Exception) {
                if (selected.contains(packageName)) {
                    apps.add(AppItem(packageName))
                }
            }
        }
        return apps
    }

    private fun launcherApps(selected: Set<String>, ignored: Set<String>): List<AppItem> {
        val apps = mutableListOf<AppItem>()
        val launcherApps = getSystemService(LAUNCHER_APPS_SERVICE) as LauncherApps
        val installedPackages = mutableSetOf<String>()

        for (profile in launcherApps.profiles) {
            val profileApps = launcherApps.getActivityList(null, profile)
                .map { it.applicationInfo }
                .filter { !ignored.contains(it.packageName) }
            profileApps.forEach { appInfo ->
                installedPackages.add(appInfo.packageName)
                val profileType = if (profile == Process.myUserHandle()) "" else "(Work)"
                val appLabel = appInfo.loadLabel(packageManager).toString()
                val displayName = "$appLabel $profileType"
                apps.add(AppItem(appInfo.packageName, appInfo, displayName))
            }
        }

        // Add uninstalled apps from selectedAppList that aren't already included
        selected.forEach { packageName ->
            if (!installedPackages.contains(packageName)) {
                try {
                    val appInfo = packageManager.getApplicationInfo(packageName, 0)
                    apps.add(AppItem(packageName, appInfo, appInfo.loadLabel(packageManager).toString()))
                } catch (e: Exception) {
                    apps.add(AppItem(packageName))
                }
            }
        }

        apps.sortBy { it.displayName.lowercase() }
        return apps
    }

    private fun refreshVisibleApps() {
        val query = searchQuery
        appsAdapter?.showNewInstallsRow = query.isEmpty()
        appsAdapter?.updateData(
            if (query.isEmpty()) {
                sortSelectedItemsToTop(appItemList)
            } else {
                appItemList.filter {
                    it.displayName.contains(query, ignoreCase = true) ||
                        it.packageName.contains(query, ignoreCase = true)
                }
            }
        )
        updateSelectAllButton()
    }

    private fun setShowAllApps(show: Boolean) {
        showAllApps = show
        if (!show) {
            // Ticked packages stay visible so the user can still see what is selected.
            appItemList.removeAll { it.packageName in extraPackages && it.packageName !in selectedAppList }
            extraPackages.clear()
            refreshVisibleApps()
            return
        }
        lifecycleScope.launch {
            loadJob?.join()
            val shown = appItemList.mapTo(hashSetOf()) { it.packageName }
            val extras = withContext(Dispatchers.IO) {
                packageManager.getInstalledApplications(0)
                    .filter { it.packageName !in shown && it.packageName !in ignoredApps }
                    .map { AppItem(it.packageName, it, it.loadLabel(packageManager).toString()) }
            }
            if (!showAllApps) return@launch
            extras.filter { item -> appItemList.none { it.packageName == item.packageName } }
                .forEach {
                    extraPackages.add(it.packageName)
                    appItemList.add(it)
                }
            appItemList.sortBy { it.displayName.lowercase() }
            refreshVisibleApps()
        }
    }

    fun sortSelectedItemsToTop(appItemList: List<AppItem>): List<AppItem> {
        return appItemList.sortedWith(compareBy<AppItem> {
            !selectedAppList.contains(it.packageName)
        }.thenBy {
            it.displayName.lowercase()
        })
    }

    inner class ApplicationViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val appIcon: ImageView = itemView.findViewById(R.id.app_icon)
        val appName: TextView = itemView.findViewById(R.id.app_name)
        val checkbox: CheckBox = itemView.findViewById(R.id.checkbox)
    }

    inner class ApplicationAdapter(
        var apps: List<AppItem>,

        private val selectedAppList: HashSet<String>
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        var showNewInstallsRow = true
        private val hasNewInstallsRow get() = showNewInstallsRow && newInstallsChecked != null
        private val offset get() = if (hasNewInstallsRow) 1 else 0

        override fun getItemViewType(position: Int): Int =
            if (hasNewInstallsRow && position == 0) VIEW_NEW_INSTALLS else VIEW_APP

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            if (viewType == VIEW_NEW_INSTALLS) {
                val view = inflater.inflate(R.layout.select_apps_new_installs_item, parent, false)
                return object : RecyclerView.ViewHolder(view) {}
            }
            return ApplicationViewHolder(inflater.inflate(R.layout.select_apps_item, parent, false))
        }

        override fun onBindViewHolder(viewHolder: RecyclerView.ViewHolder, position: Int) {
            if (viewHolder !is ApplicationViewHolder) {
                val checkbox = viewHolder.itemView.findViewById<CheckBox>(R.id.checkbox)
                checkbox.setOnCheckedChangeListener(null)
                checkbox.isChecked = newInstallsChecked == true
                checkbox.setOnCheckedChangeListener { _, checked -> newInstallsChecked = checked }
                viewHolder.itemView.setOnClickListener { checkbox.isChecked = !checkbox.isChecked }
                return
            }
            val holder = viewHolder
            val appItem = apps[position - offset]

            holder.appIcon.setImageDrawable(null)
            holder.appName.text = appItem.displayName

            if (appItem.appInfo != null) {
                lifecycleScope.launch(Dispatchers.IO) {
                    val packageManager = holder.itemView.context.packageManager
                    val icon = appItem.appInfo.loadIcon(packageManager)
                    withContext(Dispatchers.Main) {
                        holder.appIcon.setImageDrawable(icon)
                    }
                }
            } else {
                holder.appIcon.setImageResource(android.R.drawable.sym_def_app_icon)
            }

            holder.checkbox.setOnCheckedChangeListener(null)
            holder.checkbox.isChecked = selectedAppList.contains(appItem.packageName)

            holder.checkbox.setOnCheckedChangeListener { _, isChecked ->
                if (isChecked) {
                    selectedAppList.add(appItem.packageName)
                } else {
                    selectedAppList.remove(appItem.packageName)
                }
            }

            holder.itemView.setOnClickListener {
                holder.checkbox.isChecked = !holder.checkbox.isChecked
                updateSelectAllButton()
            }
        }

        override fun getItemCount(): Int = apps.size + offset

        @SuppressLint("NotifyDataSetChanged")
        fun updateData(newList: List<AppItem>) {
            apps = newList
            notifyDataSetChanged()
        }
    }


    data class AppItem(
        val packageName: String,
        val appInfo: ApplicationInfo? = null,
        val displayName: String = packageName
    )

    private fun makeAddCustomPackageDialog() {
        val dialogBinding = DialogAddKeywordBinding.inflate(layoutInflater)
        dialogBinding.wHint.hint = getString(R.string.select_apps_custom_hint)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.select_apps_add_custom_title)
            .setView(dialogBinding.root)
            .setPositiveButton(getString(R.string.add)) { dialog, _ ->
                val packageName = dialogBinding.keywordInput.text.toString().trim()
                if (packageName.isNotEmpty()) {
                    // Check if package already exists in the list
                    if (appItemList.none { it.packageName == packageName }) {
                        try {
                            // Try to get app info if it's installed
                            val appInfo = packageManager.getApplicationInfo(packageName, 0)
                            val appItem = AppItem(
                                packageName,
                                appInfo,
                                appInfo.loadLabel(packageManager).toString()
                            )
                            appItemList.add(appItem)
                        } catch (e: Exception) {
                            // Add as uninstalled package if not found
                            appItemList.add(AppItem(packageName))
                        }

                        // Update the adapter with the new sorted list
                        val sortedList = sortSelectedItemsToTop(appItemList)
                        appsAdapter?.updateData(sortedList)

                        // Optionally add to selected list
                        selectedAppList.add(packageName)

                        Toast.makeText(this, getString(R.string.added_successfully), Toast.LENGTH_SHORT).show()
                    } else {
                        // Show a message if package already exists
                        Toast.makeText(this, getString(R.string.package_already_exists), Toast.LENGTH_SHORT).show()
                    }
                }
                dialog.dismiss()
            }
            .setNegativeButton(getString(R.string.cancel)) { dialog, _ ->
                dialog.dismiss()
            }
            .show()
    }
}
