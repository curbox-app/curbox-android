package neth.iecal.curbox.tipjar

import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.GridLayout
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.BottomSheetTipJarBinding
import neth.iecal.curbox.databinding.ItemTipTierBinding

/**
 * The tip jar: pick one time or monthly, then a size. Only the Play Store build opens it, through
 * [neth.iecal.curbox.utils.DonationPrompt.give]. Google Play shows the prices and takes the payment.
 */
class TipJarSheet : BottomSheetDialogFragment() {

    companion object {
        const val TAG = "tip_jar"
        private const val STATE_SELECTED = "selected"
        private const val STATE_THANKS = "thanks"

        fun show(activity: FragmentActivity) {
            val fragments = activity.supportFragmentManager
            if (fragments.isStateSaved || fragments.findFragmentByTag(TAG) != null) return
            TipJarSheet().show(fragments, TAG)
        }
    }

    private var _binding: BottomSheetTipJarBinding? = null
    private val binding get() = _binding!!

    private var selected = TipTier.default(TipTier.Kind.ONE_TIME)
    private var showingThanks = false
    private val cards = LinkedHashMap<TipTier, ItemTipTierBinding>()

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetTipJarBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        TipJar.refresh(requireContext())
        savedInstanceState?.getString(STATE_SELECTED)
            ?.let { name -> TipTier.entries.firstOrNull { it.name == name } }
            ?.let { selected = it }

        binding.toggleKind.check(if (selected.kind == TipTier.Kind.MONTHLY) R.id.btn_monthly else R.id.btn_one_time)
        binding.toggleKind.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val kind = if (checkedId == R.id.btn_monthly) TipTier.Kind.MONTHLY else TipTier.Kind.ONE_TIME
            if (kind == selected.kind) return@addOnButtonCheckedListener
            // The monthly list opens on the user's own plan, if they have one.
            selected = TipJar.monthly.value?.takeIf { kind == TipTier.Kind.MONTHLY } ?: TipTier.default(kind)
            TransitionManager.beginDelayedTransition(binding.sheet, AutoTransition().setDuration(200))
            showTiers()
        }
        showTiers()
        binding.btnTip.setOnClickListener { tip() }
        binding.btnThanksClose.setOnClickListener { dismiss() }
        if (savedInstanceState?.getBoolean(STATE_THANKS) == true) showThanks(selected, animate = false)

        viewLifecycleOwner.lifecycleScope.launch {
            combine(TipJar.prices, TipJar.unavailable, TipJar.monthly) { _, _, _ -> }.collect { render() }
        }
        // Not tied to the screen being in front, since Google Play's checkout covers it as the tip lands.
        viewLifecycleOwner.lifecycleScope.launch {
            TipJar.thanks.collect { showThanks(it, animate = true) }
        }
    }

    override fun onStart() {
        super.onStart()
        // Set after the dialog is shown so the sheet opens from the bottom at its real height.
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SELECTED, selected.name)
        outState.putBoolean(STATE_THANKS, showingThanks)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        cards.clear()
        _binding = null
    }

    private fun showTiers() {
        val grid = binding.gridTiers
        val tiers = TipTier.of(selected.kind)
        grid.removeAllViews()
        cards.clear()
        // Three monthly tips fit in one row. Four one time tips make two rows of two.
        grid.columnCount = if (tiers.size % 3 == 0) 3 else 2
        for (tier in tiers) {
            val card = ItemTipTierBinding.inflate(layoutInflater, grid, false)
            card.tvEmoji.text = tier.emoji
            card.tvLabel.setText(tier.label)
            card.root.setOnClickListener { select(tier) }
            // Same width for every card, and same height for the cards in a row.
            (card.root.layoutParams as GridLayout.LayoutParams).apply {
                rowSpec = GridLayout.spec(GridLayout.UNDEFINED, GridLayout.FILL)
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, GridLayout.FILL, 1f)
            }
            grid.addView(card.root)
            cards[tier] = card
        }
        render()
    }

    private fun select(tier: TipTier) {
        if (tier == selected) return
        selected = tier
        cards[tier]?.root?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        render()
    }

    private fun render() {
        val b = _binding ?: return
        val prices = TipJar.prices.value
        val plan = TipJar.monthly.value
        for ((tier, card) in cards) {
            card.root.isChecked = tier == selected
            card.tvBadge.isVisible = tier == plan
            val price = prices[tier]
            card.tvPrice.text = when {
                price == null -> ""
                tier.kind == TipTier.Kind.MONTHLY -> getString(R.string.tip_jar_price_monthly, price)
                else -> price
            }
        }
        val price = prices[selected]
        b.btnTip.text = when {
            selected == plan -> getString(R.string.tip_jar_manage)
            price == null -> getString(R.string.btn_tip)
            selected.kind == TipTier.Kind.ONE_TIME -> getString(R.string.tip_jar_button_price, price)
            plan != null -> getString(R.string.tip_jar_switch_price, price)
            else -> getString(R.string.tip_jar_join_price, price)
        }
        b.tvUnavailable.isVisible = TipJar.unavailable.value && prices.isEmpty()
        b.tvFooter.setText(
            if (selected.kind == TipTier.Kind.MONTHLY) R.string.tip_jar_footer_monthly else R.string.tip_jar_footer
        )
    }

    private fun tip() {
        val activity = requireActivity()
        val tier = selected
        when {
            tier == TipJar.monthly.value -> TipJar.manage(activity)
            // Without a price Google Play can't take the tip yet, so the note would only stand in the way.
            TipJar.prices.value[tier] == null -> buy(activity, tier)
            // Play forbids pointing to other ways to pay, even without naming them, so the note only
            // states the fee.
            else -> MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.tip_jar_fee_title)
                .setMessage(R.string.tip_jar_fee_body)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.tip_jar_fee_continue) { _, _ -> buy(activity, tier) }
                .show()
        }
    }

    private fun buy(activity: FragmentActivity, tier: TipTier) {
        if (!TipJar.buy(activity, tier)) {
            Toast.makeText(activity, R.string.tip_jar_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private fun showThanks(tier: TipTier, animate: Boolean) {
        val b = _binding ?: return
        showingThanks = true
        selected = tier
        if (animate) TransitionManager.beginDelayedTransition(b.sheet, AutoTransition().setDuration(250))
        b.contentChoose.isVisible = false
        b.contentThanks.isVisible = true
        b.tvThanksEmoji.text = tier.emoji
        b.tvThanksBody.setText(
            if (tier.kind == TipTier.Kind.MONTHLY) R.string.tip_jar_thanks_body_monthly else R.string.tip_jar_thanks_body
        )
        if (!animate) return
        b.tvThanksEmoji.scaleX = 0.4f
        b.tvThanksEmoji.scaleY = 0.4f
        b.tvThanksEmoji.animate().scaleX(1f).scaleY(1f)
            .setStartDelay(150).setDuration(400).setInterpolator(OvershootInterpolator()).start()
        b.root.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }
}
