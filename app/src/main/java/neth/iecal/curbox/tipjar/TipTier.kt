package neth.iecal.curbox.tipjar

import androidx.annotation.StringRes
import neth.iecal.curbox.R

/**
 * What the Play Store build's tip jar offers. Each entry is a product in Play Console, where
 * Google Play sets its price for every country. None of them unlocks anything.
 *
 * One time tips are consumable in app products, so the same tip can be given again.
 * Monthly tips are subscriptions, each with a monthly base plan.
 * Never rename a product ID: Google Play keeps people's purchases under it.
 */
enum class TipTier(val productId: String, val kind: Kind, val emoji: String, @StringRes val label: Int) {
    COOKIE("tip_small", Kind.ONE_TIME, "🍪", R.string.tip_tier_cookie),
    COFFEE("tip_medium", Kind.ONE_TIME, "☕", R.string.tip_tier_coffee),
    LUNCH("tip_large", Kind.ONE_TIME, "🍱", R.string.tip_tier_lunch),
    PIZZA("tip_huge", Kind.ONE_TIME, "🍕", R.string.tip_tier_pizza),
    SPROUT("supporter_small", Kind.MONTHLY, "🌱", R.string.tip_tier_sprout),
    FLOWER("supporter_medium", Kind.MONTHLY, "🌼", R.string.tip_tier_flower),
    TREE("supporter_large", Kind.MONTHLY, "🌳", R.string.tip_tier_tree);

    enum class Kind { ONE_TIME, MONTHLY }

    companion object {
        fun of(kind: Kind) = entries.filter { it.kind == kind }

        fun forProduct(productId: String) = entries.firstOrNull { it.productId == productId }

        /** Picked when a list opens: the second smallest, so the smallest is still one tap away. */
        fun default(kind: Kind) = of(kind)[1]
    }
}
