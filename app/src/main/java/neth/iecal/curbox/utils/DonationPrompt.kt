package neth.iecal.curbox.utils

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.widget.TextView
import androidx.annotation.ArrayRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.FragmentActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.R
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
 * The usage screen also shows a small card now and then (see [pickCard]). It shares
 * this state, so the card and the dialog never ask on the same day, and a donate tap
 * from anywhere calms both down.
 *
 * The Play Store build cannot link to the donation page, so every ask there opens the
 * tip jar instead, and says tip rather than donate.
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

    private const val DONATE_URL = "https://curbox.app/donate"

    // Only start asking once the app has clearly become part of the user's routine.
    private const val MIN_LAUNCHES = 4

    private const val ONE_DAY_MS = 24L * 60 * 60 * 1000
    private const val BASE_COOLDOWN_DAYS = 4L
    private const val MAX_COOLDOWN_DAYS = 60L
    private const val COMMUNITY_GAP_DAYS = 2L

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
        if (now - prefs.getLong(KEY_CARD_LAST_SHOWN, 0L) < CARD_GAP_DAYS * ONE_DAY_MS) return
        // Both prompts become due around the same launch, so do not ask twice in a row.
        if (now - CommunityPrompt.shownAt(activity) < COMMUNITY_GAP_DAYS * ONE_DAY_MS) return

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

    /** When the dialog or the card last asked, or 0 if neither has yet. */
    fun lastAskedAt(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return maxOf(prefs.getLong(KEY_LAST_SHOWN, 0L), prefs.getLong(KEY_CARD_LAST_SHOWN, 0L))
    }

    /** Call once the user gives, so both the dialog and the card know the user already helped. */
    fun recordGiven(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_OPTED_OUT, true)
            .putLong(KEY_DONATE_CLICKED, System.currentTimeMillis())
            .apply()
    }

    /** Like [recordGiven], but keeps the first date, for a gift the app learns about again on every launch. */
    fun recordGivenIfNew(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getLong(KEY_DONATE_CLICKED, 0L) == 0L) recordGiven(context)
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
    //  - Respecting givers: after a donate tap there are no donate cards for months,
    //    only a rare share card.

    enum class CardKind { DONATE, SHARE }

    data class Card(val kind: CardKind, val title: String, val body: String)

    private const val CARD_MIN_INSTALL_DAYS = 7L
    private const val CARD_BASE_COOLDOWN_DAYS = 5L
    private const val CARD_MAX_COOLDOWN_DAYS = 40L
    private const val DONOR_COOLDOWN_DAYS = 90L
    private const val CARD_GAP_DAYS = 2L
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

        val installedAt = try {
            context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime
        } catch (e: Exception) {
            now
        }
        if (now - installedAt < CARD_MIN_INSTALL_DAYS * ONE_DAY_MS) return null

        // Never stack on top of the dialog or a community ask.
        if (now - prefs.getLong(KEY_LAST_SHOWN, 0L) < CARD_GAP_DAYS * ONE_DAY_MS) return null
        if (now - CommunityPrompt.shownAt(context) < CARD_GAP_DAYS * ONE_DAY_MS) return null

        val donatedAt = prefs.getLong(KEY_DONATE_CLICKED, 0L)
        val cooldownDays = if (donatedAt > 0L) {
            DONOR_COOLDOWN_DAYS
        } else {
            val dismissed = prefs.getInt(KEY_CARD_TIMES_DISMISSED, 0).coerceAtMost(4)
            (CARD_BASE_COOLDOWN_DAYS shl dismissed).coerceAtMost(CARD_MAX_COOLDOWN_DAYS)
        }
        val lastCard = maxOf(prefs.getLong(KEY_CARD_LAST_SHOWN, 0L), donatedAt)
        if (now - lastCard < cooldownDays * ONE_DAY_MS) return null

        if (Math.random() >= CARD_CHANCE) return null

        val kind = if (!canGive || donatedAt > 0L || Math.random() < SHARE_CHANCE) {
            CardKind.SHARE
        } else {
            CardKind.DONATE
        }
        val res = context.resources
        val titles = res.getStringArray(if (kind == CardKind.DONATE) R.array.donate_card_titles else R.array.share_card_titles)
        val bodies = res.getStringArray(if (kind == CardKind.DONATE) donateCardBodies() else R.array.share_card_bodies)

        // Skip the message seen last time so it always feels fresh.
        val lastKey = prefs.getString(KEY_CARD_LAST_MESSAGE, null)
        val choices = titles.indices.filter { "${kind.name}$it" != lastKey }.ifEmpty { titles.indices.toList() }
        val index = choices.random()

        prefs.edit()
            .putLong(KEY_CARD_LAST_SHOWN, now)
            .putString(KEY_CARD_LAST_MESSAGE, "${kind.name}$index")
            .apply()

        return Card(kind, titles[index], bodies[index])
    }

    private var debugIndex = 0

    private fun donateCardBodies() = giveArray(R.array.donate_card_bodies, R.array.tip_card_bodies)

    /** Debug builds only. Steps through every card in order; pass 1 for the next one. */
    fun debugCard(context: Context, step: Int): Card {
        val res = context.resources
        val donateCards = if (canGive) {
            res.getStringArray(R.array.donate_card_titles)
                .zip(res.getStringArray(donateCardBodies()))
                .map { Card(CardKind.DONATE, it.first, it.second) }
        } else {
            emptyList()
        }
        val cards = donateCards +
            res.getStringArray(R.array.share_card_titles)
                .zip(res.getStringArray(R.array.share_card_bodies))
                .map { Card(CardKind.SHARE, it.first, it.second) }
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
            CardKind.DONATE -> give(activity)
            CardKind.SHARE -> {
                prefs.edit().putBoolean(KEY_OPTED_OUT, true).apply()
                shareProject(activity)
            }
        }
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
