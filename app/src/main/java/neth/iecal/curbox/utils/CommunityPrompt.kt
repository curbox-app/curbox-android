package neth.iecal.curbox.utils

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.DialogCommunityPromptBinding

/**
 * One time invites to the Curbox community: first the community pages, then, much
 * later, a star on GitHub.
 *
 * Curbox is offline, so it has no way to push urgent news to its users. The invite
 * waits for a few app opens so it does not pile onto onboarding. Someone who has the
 * Discord app only sees Discord, since joining from there takes one tap.
 *
 * The star ask waits until Curbox has been in use for a while, and only goes to people
 * who have the GitHub app. Without the app it lands on a sign in page, so it is not worth
 * asking.
 *
 * Each ask shows once. At most one shows on a launch, and never within a couple of days
 * of another ask, the donation prompt included. Opening Discord or the repository from
 * anywhere else in the app counts as answering, so the user is not asked again.
 */
object CommunityPrompt {

    private const val PREFS = "AppPreferences"
    private const val KEY_LAUNCH_COUNT = "community_launch_count"
    private const val KEY_SHOWN_AT = "community_prompt_shown_at"
    private const val KEY_STAR_SHOWN_AT = "star_prompt_shown_at"
    private const val KEY_DISCORD_OPENED = "community_discord_opened"
    private const val KEY_REPO_OPENED = "community_repo_opened"

    private const val SHOW_ON_LAUNCH = 4
    private const val STAR_MIN_LAUNCHES = 8
    private const val STAR_MIN_INSTALL_DAYS = 7L
    private const val ASK_GAP_DAYS = 2L
    private const val ONE_DAY_MS = 24L * 60 * 60 * 1000

    private const val DISCORD_URL = "https://discord.com/invite/Vs9mwUtuCN"
    private const val TELEGRAM_URL = "https://t.me/curboxapp"
    private const val REDDIT_URL = "https://www.reddit.com/r/curbox"
    private const val REPO_URL = "https://github.com/curbox-app/curbox-android"

    private const val DISCORD_PACKAGE = "com.discord"
    private const val GITHUB_PACKAGE = "com.github.android"

    private enum class Ask { INVITE, STAR }

    /** Records this app open and shows an ask when one is due. Returns true when one was shown. */
    fun maybeShow(activity: AppCompatActivity): Boolean {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (isInviteDone(prefs) && isStarDone(prefs)) return false

        // Wait for the terms dialog and onboarding to be out of the way.
        if (!prefs.getBoolean("hasAcceptedTerms", false)) return false
        if (!prefs.getBoolean("isFirstLaunchComplete", false)) return false

        val launchCount = prefs.getInt(KEY_LAUNCH_COUNT, 0) + 1
        prefs.edit().putInt(KEY_LAUNCH_COUNT, launchCount).apply()

        val ask = nextAsk(activity, prefs, launchCount) ?: return false
        // The usage screen opens onboarding on top when a permission is missing, which would hide this.
        if (!PermissionUtils.hasAllRequiredPermissions(activity)) return false

        when (ask) {
            Ask.INVITE -> {
                prefs.edit().putLong(KEY_SHOWN_AT, System.currentTimeMillis()).apply()
                showInvite(activity)
            }
            Ask.STAR -> {
                prefs.edit().putLong(KEY_STAR_SHOWN_AT, System.currentTimeMillis()).apply()
                showStar(activity)
            }
        }
        return true
    }

    private fun nextAsk(context: Context, prefs: SharedPreferences, launchCount: Int): Ask? {
        val now = System.currentTimeMillis()
        val lastAsk = maxOf(shownAt(context), DonationPrompt.lastAskedAt(context))
        if (now - lastAsk < ASK_GAP_DAYS * ONE_DAY_MS) return null

        if (!isInviteDone(prefs)) {
            return if (launchCount >= SHOW_ON_LAUNCH) Ask.INVITE else null
        }
        if (isStarDone(prefs) || launchCount < STAR_MIN_LAUNCHES) return null
        if (now - installedAt(context, now) < STAR_MIN_INSTALL_DAYS * ONE_DAY_MS) return null
        return if (hasApp(context, GITHUB_PACKAGE)) Ask.STAR else null
    }

    private fun isInviteDone(prefs: SharedPreferences) =
        prefs.contains(KEY_SHOWN_AT) || prefs.getBoolean(KEY_DISCORD_OPENED, false)

    private fun isStarDone(prefs: SharedPreferences) =
        prefs.contains(KEY_STAR_SHOWN_AT) || prefs.getBoolean(KEY_REPO_OPENED, false)

    /** When the last of these asks was shown, or 0 if none has been yet. */
    fun shownAt(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return maxOf(prefs.getLong(KEY_SHOWN_AT, 0L), prefs.getLong(KEY_STAR_SHOWN_AT, 0L))
    }

    /** Opens the Curbox Discord server, and remembers it so the invite is not shown. */
    fun openDiscord(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_DISCORD_OPENED, true).apply()
        openUrl(context, DISCORD_URL, DISCORD_PACKAGE)
    }

    /** Opens the Curbox repository, and remembers it so the star ask is not shown. */
    fun openRepo(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_REPO_OPENED, true).apply()
        openUrl(context, REPO_URL, GITHUB_PACKAGE)
    }

    private fun showInvite(activity: AppCompatActivity) {
        val binding = DialogCommunityPromptBinding.inflate(activity.layoutInflater)

        val dialog = MaterialAlertDialogBuilder(activity)
            .setView(binding.root)
            .setNegativeButton(R.string.community_prompt_dismiss, null)
            .show()

        if (hasApp(activity, DISCORD_PACKAGE)) {
            binding.textCommunityFooter.setText(R.string.community_prompt_footer_discord)
            binding.btnCommunityTelegram.isVisible = false
            binding.btnCommunityReddit.isVisible = false
        }

        binding.btnCommunityDiscord.setOnClickListener {
            openDiscord(activity)
            dialog.dismiss()
        }
        mapOf(
            binding.btnCommunityTelegram to TELEGRAM_URL,
            binding.btnCommunityReddit to REDDIT_URL
        ).forEach { (button, url) ->
            button.setOnClickListener {
                openUrl(activity, url)
                dialog.dismiss()
            }
        }
    }

    private fun showStar(activity: AppCompatActivity) {
        MaterialAlertDialogBuilder(activity)
            .setView(R.layout.dialog_star_prompt)
            .setPositiveButton(R.string.star_prompt_open) { _, _ -> openRepo(activity) }
            .setNegativeButton(R.string.community_prompt_dismiss, null)
            .show()
    }

    private fun hasApp(context: Context, packageName: String): Boolean = try {
        context.packageManager.getApplicationInfo(packageName, 0).enabled
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    private fun installedAt(context: Context, fallback: Long): Long = try {
        context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime
    } catch (e: Exception) {
        fallback
    }

    // The app is where the user is signed in, so joining or starring takes one tap there.
    private fun openUrl(context: Context, url: String, appPackage: String? = null) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        if (appPackage != null) {
            try {
                context.startActivity(Intent(intent).setPackage(appPackage))
                return
            } catch (e: ActivityNotFoundException) {
                // Not installed, or it does not take this link. The browser can.
            }
        }
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
