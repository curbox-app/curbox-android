package neth.iecal.curbox.ui.fragments.main.reducers

import android.os.Bundle
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.R

import android.content.Intent
import neth.iecal.curbox.ui.activity.FragmentActivity
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.ViewUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.grayscale.GrayscaleFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker.AppBlockerGroupsFragment

class ReducersFragment : Fragment() {
    private var bottomNav: View? = null
    private var bottomNavListener: View.OnLayoutChangeListener? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_reducers, container, false)
        val appBlockerCard = view.findViewById<MaterialCardView>(R.id.card_app_blocker)
        val reelBlockerCard = view.findViewById<MaterialCardView>(R.id.card_reels_blocker)
        val autoDndCard = view.findViewById<MaterialCardView>(R.id.card_autodnd)
        
        view.findViewById<MaterialButton>(R.id.btn_help).setOnClickListener {
            ViewUtils.showHelpPopup(it, getString(R.string.help_reducers), "https://curbox.app/docs/reducers/overview/")
        }

        val unlockButton = view.findViewById<ExtendedFloatingActionButton>(R.id.fab_unlock)
        unlockButton.setOnClickListener { UnlockSheet.show(childFragmentManager) }
        val askAiButton = view.findViewById<ExtendedFloatingActionButton>(R.id.fab_ask_ai)
        askAiButton.setOnClickListener { AskAiSheet.show(childFragmentManager) }
        view.findViewById<NestedScrollView>(R.id.reducers_scroll).setOnScrollChangeListener(
            NestedScrollView.OnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                if (scrollY > oldScrollY) {
                    unlockButton.shrink()
                    askAiButton.shrink()
                } else if (scrollY < oldScrollY) {
                    unlockButton.extend()
                    askAiButton.extend()
                }
            }
        )
        keepAboveBottomNav(unlockButton, askAiButton)

        appBlockerCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", AppBlockerGroupsFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }
        
        reelBlockerCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.blockertools.reelBlocker.ReelBlockerFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        autoDndCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.blockertools.autodnd.AutoDndFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val reelCounterCard = view.findViewById<MaterialCardView>(R.id.card_reel_counter)
        reelCounterCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.reel_counter.ReelCounterFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }
        
        val grayscaleCard = view.findViewById<MaterialCardView>(R.id.card_grayscale)
        grayscaleCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", GrayscaleFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }
        
        val intentsCard = view.findViewById<MaterialCardView>(R.id.card_intents)
        intentsCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.mindful_messages.MindfulMessagesFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val sipStretchCard = view.findViewById<MaterialCardView>(R.id.card_sip_stretch)
        sipStretchCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.sip_stretch.SipStretchFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val nudgesCard = view.findViewById<MaterialCardView>(R.id.card_nudges)
        nudgesCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.nudges.NudgesFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val scheduledNotificationsCard = view.findViewById<MaterialCardView>(R.id.card_scheduled_notifications)
        scheduledNotificationsCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.scheduled_notifications.ScheduledNotificationsFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val urgeSurfCard = view.findViewById<MaterialCardView>(R.id.card_urge_surf)
        urgeSurfCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.urge_surf.UrgeSurfFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val uiHiderCard = view.findViewById<MaterialCardView>(R.id.card_ui_hider)
        uiHiderCard.isVisible = BuildConfig.SUPPORTS_UI_HIDER
        uiHiderCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider.UiHiderFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val intentsLogCard = view.findViewById<MaterialCardView>(R.id.card_logged_intents)
        intentsLogCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.analytics.IntentsLogFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val blockLogCard = view.findViewById<MaterialCardView>(R.id.card_block_log)
        blockLogCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.analytics.BlockLogFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val advancedAnalyticsCard = view.findViewById<MaterialCardView>(R.id.card_advanced_analytics)
        advancedAnalyticsCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.analytics.AdvancedAnalyticsFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val apiCard = view.findViewById<MaterialCardView>(R.id.card_api)
        apiCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.api.ApiFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val tamperProtectionCard = view.findViewById<MaterialCardView>(R.id.card_tamper_protection)
        tamperProtectionCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.advanced.TamperProtectionFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val serviceProtectionCard = view.findViewById<MaterialCardView>(R.id.card_service_protection)
        serviceProtectionCard.setOnClickListener {
            val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", neth.iecal.curbox.ui.fragments.main.reducers.advanced.ServiceProtectionFragment.FRAGMENT_ID)
            }
            startActivity(intent)
        }

        val selfAwarenessHeader = view.findViewById<View>(R.id.self_awareness_header)
        val selfAwarenessContent = view.findViewById<View>(R.id.self_awareness_content)
        val selfAwarenessArrow = view.findViewById<ImageView>(R.id.self_awareness_arrow)
        selfAwarenessHeader.setOnClickListener {
            val isVisible = selfAwarenessContent.isVisible
            TransitionManager.beginDelayedTransition(view.findViewById(R.id.reducers_root), AutoTransition())
            selfAwarenessContent.isVisible = !isVisible
            selfAwarenessArrow.animate().rotation(if (isVisible) 0f else 90f).start()
        }

        val reducerLogsHeader = view.findViewById<View>(R.id.reducer_logs_header)
        val reducerLogsContent = view.findViewById<View>(R.id.reducer_logs_content)
        val reducerLogsArrow = view.findViewById<ImageView>(R.id.reducer_logs_arrow)
        reducerLogsHeader.setOnClickListener {
            val isVisible = reducerLogsContent.isVisible
            TransitionManager.beginDelayedTransition(view.findViewById(R.id.reducers_root), AutoTransition())
            reducerLogsContent.isVisible = !isVisible
            reducerLogsArrow.animate().rotation(if (isVisible) 0f else 90f).start()
        }

        val advancedHeader = view.findViewById<View>(R.id.advanced_header)
        val advancedContent = view.findViewById<View>(R.id.advanced_content)
        val advancedArrow = view.findViewById<ImageView>(R.id.advanced_arrow)
        advancedHeader.setOnClickListener {
            val isVisible = advancedContent.isVisible
            TransitionManager.beginDelayedTransition(view.findViewById(R.id.reducers_root), AutoTransition())
            advancedContent.isVisible = !isVisible
            advancedArrow.animate().rotation(if (isVisible) 0f else 90f).start()
        }

        return view
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val askAiButton = view.findViewById<View>(R.id.fab_ask_ai)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                DataStoreManager(requireContext().applicationContext).settings
                    .map { it.isAskAiHidden }
                    .distinctUntilChanged()
                    .collect { hidden -> askAiButton.isVisible = !hidden }
            }
        }
    }

    override fun onDestroyView() {
        bottomNavListener?.let { bottomNav?.removeOnLayoutChangeListener(it) }
        bottomNavListener = null
        bottomNav = null
        super.onDestroyView()
    }

    /**
     * This screen draws behind the bottom navigation, which grows once it pads itself for the
     * gesture bar. Changing layout from inside its layout pass must wait a frame.
     */
    private fun keepAboveBottomNav(vararg buttons: View) {
        val nav = activity?.findViewById<View>(R.id.bottom_nav) ?: return
        val baseMargins = buttons.map { (it.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin }
        val listener = View.OnLayoutChangeListener { navView, _, _, _, _, _, _, _, _ ->
            buttons.forEachIndexed { index, button ->
                val params = button.layoutParams as ViewGroup.MarginLayoutParams
                val margin = baseMargins[index] + if (navView.isShown) navView.height else 0
                if (params.bottomMargin != margin) {
                    params.bottomMargin = margin
                    button.post { button.layoutParams = params }
                }
            }
        }
        bottomNav = nav
        bottomNavListener = listener
        nav.addOnLayoutChangeListener(listener)
        if (nav.isLaidOut) listener.onLayoutChange(nav, 0, 0, 0, 0, 0, 0, 0, 0)
    }
}
