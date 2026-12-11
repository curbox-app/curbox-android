package neth.iecal.curbox.utils

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.annotation.ArrayRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.FragmentActivity
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.ViewDonateCardBinding
import neth.iecal.curbox.tipjar.TipJarSheet

/**
 * Periodic donation prompt.
 *
 * The timing and copy lean on a few well known, non manipulative persuasion ideas:
 *  - Peak end / reciprocity: we only ask after the user has opened the app several
 *    times, so the request lands after they have already gotten value, not before.
 *  - Reduced reactance: every dialog offers an easy, honest way out ("Maybe later")
 *    and a free alternative ("share instead"), so saying no never feels trapped.
 *  - Decreasing frequency: the cooldown between asks doubles each time it is shown,
 *    so a user who keeps declining is bothered less and less instead of more.
 *
 * The usage screen also shows a small card now and then (see [pickCard]), and so does
 * the end of a long focus session (see [maybeAskAfterFocus]). They share this state, so
 * no two asks land within a couple of days, and a donate tap from anywhere calms all of them.
 *
 * The Play Store build cannot link to the donation page, so every ask there opens the
 * tip jar instead, and says tip rather than donate. The tip jar also knows how much the
 * user gave (see [Giving]), so a small tip earns a longer rest than none, a big one a
 * longer rest still, and a monthly tip ends the money asks.
 *
 * State lives in the existing "AppPreferences" SharedPreferences, matching the rest
 * of the app's lightweight flags.
 */
object DonationPrompt {

    private const val PREFS = "AppPreferences"
    private const val KEY_LAUNCH_COUNT = "donate_launch_count"
    private const val KEY_LAST_SHOWN = "donate_last_shown"
    private const val KEY_TIMES_SHOWN = "donate_times_shown"
    private const val KEY_OPTED_OUT = "donate_opted_out"
    private const val KEY_DONATE_CLICKED = "donate_clicked_at"
    private const val KEY_CARD_LAST_SHOWN = "donate_card_last_shown"
    private const val KEY_CARD_TIMES_DISMISSED = "donate_card_times_dismissed"
    private const val KEY_CARD_LAST_MESSAGE = "donate_card_last_message"
    private const val KEY_GIVEN_POINTS = "donate_given_points"
    private const val KEY_MONTHLY = "donate_monthly_tipper"
    private const val KEY_FOCUS_LAST_SHOWN = "donate_focus_last_shown"
    private const val KEY_FOCUS_SESSIONS = "donate_focus_sessions"
    private const val KEY_FOCUS_TIMES_DISMISSED = "donate_focus_times_dismissed"

    private const val DONATE_URL = "https://curbox.app/donate"

    // Only start asking once the app has clearly become part of the user's routine.
    private const val MIN_LAUNCHES = 4

    private const val ONE_DAY_MS = 24L * 60 * 60 * 1000
    private const val BASE_COOLDOWN_DAYS = 4L
    private const val MAX_COOLDOWN_DAYS = 60L

    // No two asks of any kind, community ones included, land closer than this.
    private const val ASK_GAP_DAYS = 2L

    /** True when the user has a way to give: the donation page, or the Play Store tip jar. */
    val canGive: Boolean
        get() = BuildConfig.SUPPORTS_DONATIONS || BuildConfig.SUPPORTS_TIP_JAR

    /** Picks the copy that says tip in the Play Store build, and donate everywhere else. */
    @StringRes
    fun giveText(@StringRes donate: Int, @StringRes tip: Int) = if (BuildConfig.SUPPORTS_TIP_JAR) tip else donate

    @ArrayRes
    private fun giveArray(@ArrayRes donate: Int, @ArrayRes tip: Int) = if (BuildConfig.SUPPORTS_TIP_JAR) tip else donate

    /** Opens the tip jar in the Play Store build, or the donation page everywhere else. */
    fun give(activity: FragmentActivity) {
        if (BuildConfig.SUPPORTS_TIP_JAR) {
            // The tip jar records a tip once Google Play confirms it, not on this tap.
            TipJarSheet.show(activity)
        } else if (BuildConfig.SUPPORTS_DONATIONS) {
            // Nothing tells us whether a donation went through, so the tap counts.
            recordGiven(activity)
            openUrl(activity, DONATE_URL)
        }
    }

    /**
     * Records this app open and, when the timing is right, shows the prompt.
     * Safe to call on every main screen launch.
     */
    fun maybeShow(activity: AppCompatActivity) {
        if (!canGive) return
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        if (prefs.getBoolean(KEY_OPTED_OUT, false)) return

        val launchCount = prefs.getInt(KEY_LAUNCH_COUNT, 0) + 1
        prefs.edit().putInt(KEY_LAUNCH_COUNT, launchCount).apply()

        if (launchCount < MIN_LAUNCHES) return

        val timesShown = prefs.getInt(KEY_TIMES_SHOWN, 0)
        val lastShown = prefs.getLong(KEY_LAST_SHOWN, 0L)
        val now = System.currentTimeMillis()

        if (now - lastShown < cooldownMs(timesShown)) return
        if (askedElsewhereRecently(activity, prefs, now, KEY_CARD_LAST_SHOWN, KEY_FOCUS_LAST_SHOWN)) return

        show(activity, prefs, timesShown, now)
    }

    private fun cooldownMs(timesShown: Int): Long {
        val days = (BASE_COOLDOWN_DAYS shl timesShown).coerceAtMost(MAX_COOLDOWN_DAYS)
        return days * ONE_DAY_MS
    }

    private fun show(activity: AppCompatActivity, prefs: SharedPreferences, timesShown: Int, now: Long) {
        prefs.edit()
            .putLong(KEY_LAST_SHOWN, now)
            .putInt(KEY_TIMES_SHOWN, timesShown + 1)
            .apply()

        val view = activity.layoutInflater.inflate(R.layout.dialog_donation, null)
        view.findViewById<TextView>(R.id.text_donate_pitch).setText(giveText(R.string.donate_pitch, R.string.tip_jar_pitch))
        view.findViewById<TextView>(R.id.text_donate_footer)
            .setText(giveText(R.string.donate_prompt_footer, R.string.tip_prompt_footer))

        MaterialAlertDialogBuilder(activity)
            .setView(view)
            // Acting once is enough. Once the user has helped, we stop asking and they
            // can still donate any time from the Info screen.
            .setPositiveButton(giveText(R.string.donate_prompt_give, R.string.btn_tip)) { _, _ ->
                give(activity)
            }
            .setNeutralButton(R.string.donate_prompt_share) { _, _ ->
                prefs.edit().putBoolean(KEY_OPTED_OUT, true).apply()
                shareProject(activity)
            }
            .setNegativeButton(R.string.donate_prompt_later, null)
            .show()
    }

    /** When the dialog, the usage card, or the focus card last asked, or 0 if none has yet. */
    fun lastAskedAt(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return maxOf(
            prefs.getLong(KEY_LAST_SHOWN, 0L),
            prefs.getLong(KEY_CARD_LAST_SHOWN, 0L),
            prefs.getLong(KEY_FOCUS_LAST_SHOWN, 0L)
        )
    }

    private fun askedElsewhereRecently(context: Context, prefs: SharedPreferences, now: Long, vararg keys: String): Boolean {
        val gap = ASK_GAP_DAYS * ONE_DAY_MS
        return keys.any { now - prefs.getLong(it, 0L) < gap } || now - CommunityPrompt.shownAt(context) < gap
    }

    /**
     * Call once the user gives, so every ask knows the user already helped. [points] is how much
     * they gave, as [neth.iecal.curbox.tipjar.TipTier.weight] counts it, or 0 when that is unknown.
     */
    fun recordGiven(context: Context, points: Int = 0) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_OPTED_OUT, true)
            .putLong(KEY_DONATE_CLICKED, System.currentTimeMillis())
            .putInt(KEY_GIVEN_POINTS, prefs.getInt(KEY_GIVEN_POINTS, 0) + points)
            .apply()
    }

    /** Like [recordGiven], but only once, for a gift the app learns about again on every launch. */
    fun recordGivenIfNew(context: Context, points: Int = 0) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getLong(KEY_DONATE_CLICKED, 0L) == 0L) recordGiven(context, points)
    }

    /** The tip jar calls this whenever it learns whether the user has a monthly tip running. */
    fun setMonthlyTipper(context: Context, active: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_MONTHLY, active).apply()
    }

    // ---- What the user has given ----
    //
    // Thanking people by asking less is the point. Someone who tipped once has already
    // said yes, so asking again soon reads as ungrateful. Each point buys about six weeks
    // of quiet: a cookie rests for 45 days, a pizza night for half a year. Only small
    // tippers ever see a "tip again" ask, worded as a thank you first. Big tippers and
    // monthly tippers only get a rare share card.
    //
    // Only the tip jar knows how much was given. A tap on the donation page might not have
    // gone through, so it counts as unknown and keeps the old rule: three quiet months,
    // then share cards only.

    private const val REST_DAYS_PER_POINT = 45L
    private const val MAX_REST_DAYS = 365L
    private const val UNKNOWN_GIFT_REST_DAYS = 90L
    private const val MONTHLY_REST_DAYS = 120L
    private const val BIG_GIFT_POINTS = 4

    private class Giving(val givenAt: Long, val points: Int, val monthly: Boolean) {
        val hasGiven get() = givenAt > 0L || monthly

        /** True when Curbox may ask this giver for another tip, rather than only a share. */
        val mayAskAgain get() = !monthly && points in 1 until BIG_GIFT_POINTS

        /** Days to wait after the last gift before asking anything again. */
        val restDays: Long
            get() = when {
                monthly -> MONTHLY_REST_DAYS
                points == 0 -> UNKNOWN_GIFT_REST_DAYS
                else -> (REST_DAYS_PER_POINT * points).coerceAtMost(MAX_REST_DAYS)
            }
    }

    private fun giving(prefs: SharedPreferences) = Giving(
        givenAt = prefs.getLong(KEY_DONATE_CLICKED, 0L),
        points = prefs.getInt(KEY_GIVEN_POINTS, 0),
        monthly = prefs.getBoolean(KEY_MONTHLY, false)
    )

    private fun installedForAWeek(context: Context, now: Long): Boolean {
        val installedAt = try {
            context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime
        } catch (e: Exception) {
            now
        }
        return now - installedAt >= CARD_MIN_INSTALL_DAYS * ONE_DAY_MS
    }

    // ---- Usage screen card ----
    //
    // Why it works the way it does:
    //  - Earned timing: nothing shows in the first week, so the ask comes after Curbox
    //    has already given the user something.
    //  - Variable timing: once due, the card only rolls in on some app opens. A card that
    //    sits there every day turns into wallpaper and gets ignored.
    //  - Plain copy and one tap to close: stating the facts without guilt or jokes, plus
    //    an easy exit, keeps the ask feeling like a favor, not a toll.
    //  - Small asks first: about a third of cards only ask for a share. Saying yes to a
    //    free favor makes people see themselves as supporters, which makes a later
    //    donation more likely (foot in the door).
    //  - Backing off: each close stretches the wait, so the card fades for people who
    //    keep saying no.
    //  - Respecting givers: after a gift the card rests for as long as [Giving] says,
    //    then comes back as a thank you that asks for another small tip, or a share.

    enum class CardKind { DONATE, GIVE_AGAIN, SHARE }

    data class Card(val kind: CardKind, val title: String, val body: String)

    private const val CARD_MIN_INSTALL_DAYS = 7L
    private const val CARD_BASE_COOLDOWN_DAYS = 5L
    private const val CARD_MAX_COOLDOWN_DAYS = 40L
    private const val CARD_CHANCE = 0.35
    private const val SHARE_CHANCE = 0.35

    // Decided once per app session, so switching tabs does not reroll or flash the card.
    private var sessionCardDecided = false
    private var sessionCard: Card? = null

    /** Returns the card to show on the usage screen this session, or null for none. */
    fun pickCard(context: Context): Card? {
        // Debug builds always show a card so the copy can be reviewed.
        if (BuildConfig.DEBUG) return debugCard(context, 0)
        if (sessionCardDecided) return sessionCard
        sessionCardDecided = true
        sessionCard = chooseCard(context)
        return sessionCard
    }

    private fun chooseCard(context: Context): Card? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()

        if (!installedForAWeek(context, now)) return null
        if (askedElsewhereRecently(context, prefs, now, KEY_LAST_SHOWN, KEY_FOCUS_LAST_SHOWN)) return null

        val giving = giving(prefs)
        val cooldownDays = if (giving.hasGiven) {
            giving.restDays
        } else {
            val dismissed = prefs.getInt(KEY_CARD_TIMES_DISMISSED, 0).coerceAtMost(4)
            (CARD_BASE_COOLDOWN_DAYS shl dismissed).coerceAtMost(CARD_MAX_COOLDOWN_DAYS)
        }
        val lastCard = maxOf(prefs.getLong(KEY_CARD_LAST_SHOWN, 0L), giving.givenAt)
        if (now - lastCard < cooldownDays * ONE_DAY_MS) return null

        if (Math.random() >= CARD_CHANCE) return null

        val kind = when {
            !canGive -> CardKind.SHARE
            giving.hasGiven -> if (giving.mayAskAgain && Math.random() >= SHARE_CHANCE) CardKind.GIVE_AGAIN else CardKind.SHARE
            Math.random() < SHARE_CHANCE -> CardKind.SHARE
            else -> CardKind.DONATE
        }
        return takeCard(context, prefs, kind, now, KEY_CARD_LAST_SHOWN)
    }

    /** Picks a message for [kind], skipping the one seen last time so it always feels fresh, and marks [shownKey]. */
    private fun takeCard(context: Context, prefs: SharedPreferences, kind: CardKind, now: Long, shownKey: String): Card {
        val (titles, bodies) = messages(context, kind)
        val lastKey = prefs.getString(KEY_CARD_LAST_MESSAGE, null)
        val choices = titles.indices.filter { "${kind.name}$it" != lastKey }.ifEmpty { titles.indices.toList() }
        val index = choices.random()

        prefs.edit()
            .putLong(shownKey, now)
            .putString(KEY_CARD_LAST_MESSAGE, "${kind.name}$index")
            .apply()

        return Card(kind, titles[index], bodies[index])
    }

    private fun messages(context: Context, kind: CardKind): Pair<Array<String>, Array<String>> {
        val res = context.resources
        return when (kind) {
            CardKind.DONATE -> res.getStringArray(R.array.donate_card_titles) to res.getStringArray(donateCardBodies())
            CardKind.GIVE_AGAIN -> res.getStringArray(R.array.tip_again_card_titles) to res.getStringArray(R.array.tip_again_card_bodies)
            CardKind.SHARE -> res.getStringArray(R.array.share_card_titles) to res.getStringArray(R.array.share_card_bodies)
        }
    }

    /** The label for a card's button. */
    @StringRes
    fun actionText(kind: CardKind) = when (kind) {
        CardKind.DONATE -> giveText(R.string.donate_card_donate, R.string.btn_tip)
        CardKind.GIVE_AGAIN -> R.string.btn_tip_again
        CardKind.SHARE -> R.string.donate_card_share
    }

    private var debugIndex = 0

    private fun donateCardBodies() = giveArray(R.array.donate_card_bodies, R.array.tip_card_bodies)

    /** Debug builds only. Steps through every card in order; pass 1 for the next one. */
    fun debugCard(context: Context, step: Int): Card {
        val kinds = when {
            // Only the tip jar knows how much was given, so only it ever asks again.
            BuildConfig.SUPPORTS_TIP_JAR -> listOf(CardKind.DONATE, CardKind.GIVE_AGAIN, CardKind.SHARE)
            canGive -> listOf(CardKind.DONATE, CardKind.SHARE)
            else -> listOf(CardKind.SHARE)
        }
        val cards = kinds.flatMap { kind ->
            val (titles, bodies) = messages(context, kind)
            titles.zip(bodies).map { Card(kind, it.first, it.second) }
        } + focusMessages(context).let { (titles, bodies) ->
            if (canGive) titles.zip(bodies).map { Card(CardKind.DONATE, it.first, it.second) } else emptyList()
        }
        debugIndex = (debugIndex + step).mod(cards.size)
        return cards[debugIndex]
    }

    /** The user closed the card without acting, so wait longer next time. */
    fun onCardDismissed(context: Context) {
        sessionCard = null
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putInt(KEY_CARD_TIMES_DISMISSED, prefs.getInt(KEY_CARD_TIMES_DISMISSED, 0) + 1).apply()
    }

    fun onCardAction(activity: FragmentActivity, card: Card) {
        sessionCard = null
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Acting is a yes, so undo the back off from earlier closes.
        prefs.edit().putInt(KEY_CARD_TIMES_DISMISSED, 0).apply()
        when (card.kind) {
            CardKind.DONATE, CardKind.GIVE_AGAIN -> give(activity)
            CardKind.SHARE -> {
                prefs.edit().putBoolean(KEY_OPTED_OUT, true).apply()
                shareProject(activity)
            }
        }
    }

    // ---- After a focus session ----
    //
    // Right after a long session the user has just watched Curbox work for them, which
    // makes it the warmest moment to ask (peak end). So it is also the easiest moment to
    // overdo, which is why this ask is the rarest:
    //  - Only after a session of at least 20 minutes, and only after a few of them, so
    //    it never lands on someone's first try at focus mode.
    //  - Only on some of the sessions that qualify, and with the same back off and gift
    //    rest as the usage card, kept separately so closing one does not quiet the other.
    //  - No share asks here. The focus card the user just closed already offers sharing.
    //  - It shows after the focus card closes, never on top of it, so the user's own
    //    moment comes first.

    private const val FOCUS_MIN_MS = 20 * 60_000L
    private const val FOCUS_SESSIONS_BETWEEN = 3
    private const val FOCUS_BASE_COOLDOWN_DAYS = 10L
    private const val FOCUS_MAX_COOLDOWN_DAYS = 60L
    private const val FOCUS_CHANCE = 0.5

    /** Debug builds only. Shows the focus ask after the next focus card, whatever the timing. */
    var forceNextFocusAsk = false

    /** Call once the focus card for a session of [focusMs] closes. Shows a small ask when the timing is right. */
    fun maybeAskAfterFocus(activity: FragmentActivity, focusMs: Long) {
        if (activity.isFinishing || activity.supportFragmentManager.isStateSaved) return
        val card = chooseFocusCard(activity, focusMs) ?: return
        showFocusCard(activity, card)
    }

    private fun chooseFocusCard(context: Context, focusMs: Long): Card? {
        if (!canGive) return null
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val giving = giving(prefs)

        if (BuildConfig.DEBUG && forceNextFocusAsk) {
            forceNextFocusAsk = false
            return focusCard(context, prefs, giving, now)
        }
        if (focusMs < FOCUS_MIN_MS) return null

        val sessions = prefs.getInt(KEY_FOCUS_SESSIONS, 0) + 1
        prefs.edit().putInt(KEY_FOCUS_SESSIONS, sessions).apply()
        if (sessions < FOCUS_SESSIONS_BETWEEN) return null

        if (!installedForAWeek(context, now)) return null
        if (askedElsewhereRecently(context, prefs, now, KEY_LAST_SHOWN, KEY_CARD_LAST_SHOWN)) return null
        if (giving.hasGiven && !giving.mayAskAgain) return null

        val cooldownDays = if (giving.hasGiven) {
            giving.restDays
        } else {
            val dismissed = prefs.getInt(KEY_FOCUS_TIMES_DISMISSED, 0).coerceAtMost(4)
            (FOCUS_BASE_COOLDOWN_DAYS shl dismissed).coerceAtMost(FOCUS_MAX_COOLDOWN_DAYS)
        }
        val lastAsk = maxOf(prefs.getLong(KEY_FOCUS_LAST_SHOWN, 0L), giving.givenAt)
        if (now - lastAsk < cooldownDays * ONE_DAY_MS) return null

        if (Math.random() >= FOCUS_CHANCE) return null
        return focusCard(context, prefs, giving, now)
    }

    private fun focusCard(context: Context, prefs: SharedPreferences, giving: Giving, now: Long): Card {
        prefs.edit().putInt(KEY_FOCUS_SESSIONS, 0).apply()
        // The usage card picked at launch steps aside, so the user is not asked twice in one sitting.
        sessionCard = null
        if (giving.hasGiven) return takeCard(context, prefs, CardKind.GIVE_AGAIN, now, KEY_FOCUS_LAST_SHOWN)

        val (titles, bodies) = focusMessages(context)
        val index = titles.indices.random()
        prefs.edit().putLong(KEY_FOCUS_LAST_SHOWN, now).apply()
        return Card(CardKind.DONATE, titles[index], bodies[index])
    }

    private fun focusMessages(context: Context): Pair<Array<String>, Array<String>> {
        val res = context.resources
        return res.getStringArray(R.array.focus_ask_titles) to
            res.getStringArray(giveArray(R.array.focus_ask_bodies, R.array.focus_ask_tip_bodies))
    }

    /** The same card as on the usage screen, floating at the bottom of the screen. */
    private fun showFocusCard(activity: FragmentActivity, card: Card) {
        val dialog = BottomSheetDialog(activity)
        val cardView = ViewDonateCardBinding.inflate(activity.layoutInflater)
        cardView.tvDonateCardTitle.text = card.title
        cardView.tvDonateCardBody.text = card.body
        cardView.btnDonateCardAction.setText(actionText(card.kind))
        cardView.btnDonateCardAction.setOnClickListener {
            // Acting is a yes, so undo the back off from earlier closes.
            activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(KEY_FOCUS_TIMES_DISMISSED, 0).apply()
            dialog.dismiss()
            give(activity)
        }
        cardView.btnDonateCardClose.setOnClickListener { dialog.cancel() }
        // Closing, swiping it away, tapping outside, and going back all count as a no.
        dialog.setOnCancelListener {
            val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs.edit().putInt(KEY_FOCUS_TIMES_DISMISSED, prefs.getInt(KEY_FOCUS_TIMES_DISMISSED, 0) + 1).apply()
        }

        val margin = (16 * activity.resources.displayMetrics.density).toInt()
        val frame = FrameLayout(activity).apply {
            setPadding(margin, margin, margin, margin)
            addView(cardView.root, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.setContentView(frame)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.setOnShowListener {
            // Only the card shows, not the sheet behind it.
            dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(Color.TRANSPARENT)
        }
        dialog.show()
    }

    private fun openUrl(context: Context, url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun shareProject(context: Context) {
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, context.getString(R.string.share_curbox_message))
            }
            context.startActivity(Intent.createChooser(intent, null))
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
