package neth.iecal.curbox.utils

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.DialogCommunityPromptBinding

/**
 * One time invite to the Curbox community pages.
 *
 * Curbox is offline, so it has no way to push urgent news to its users. The invite
 * waits for a few app opens so it does not pile onto onboarding.
 */
object CommunityPrompt {

    private const val PREFS = "AppPreferences"
    private const val KEY_LAUNCH_COUNT = "community_launch_count"
    private const val KEY_SHOWN_AT = "community_prompt_shown_at"

    private const val SHOW_ON_LAUNCH = 4

    private const val DISCORD_URL = "https://discord.com/invite/Vs9mwUtuCN"
    private const val TELEGRAM_URL = "https://t.me/curboxapp"
    private const val REDDIT_URL = "https://www.reddit.com/r/curbox"

    /** Records this app open and shows the invite when it is due. Returns true when it was shown. */
    fun maybeShow(activity: AppCompatActivity): Boolean {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_SHOWN_AT)) return false

        // Wait for the terms dialog and onboarding to be out of the way.
        if (!prefs.getBoolean("hasAcceptedTerms", false)) return false
        if (!prefs.getBoolean("isFirstLaunchComplete", false)) return false

        val launchCount = prefs.getInt(KEY_LAUNCH_COUNT, 0) + 1
        prefs.edit().putInt(KEY_LAUNCH_COUNT, launchCount).apply()
        if (launchCount < SHOW_ON_LAUNCH) return false
        // The usage screen opens onboarding on top when a permission is missing, which would hide this.
        if (!PermissionUtils.hasAllRequiredPermissions(activity)) return false

        prefs.edit().putLong(KEY_SHOWN_AT, System.currentTimeMillis()).apply()
        show(activity)
        return true
    }

    /** When the invite was shown, or 0 if it has not been yet. */
    fun shownAt(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_SHOWN_AT, 0L)

    private fun show(activity: AppCompatActivity) {
        val binding = DialogCommunityPromptBinding.inflate(activity.layoutInflater)
        if (BuildConfig.SHOWS_ADS) binding.textCommunityBody.setText(R.string.community_prompt_body_ads)

        val dialog = MaterialAlertDialogBuilder(activity)
            .setView(binding.root)
            .setNegativeButton(R.string.community_prompt_dismiss, null)
            .show()

        mapOf(
            binding.btnCommunityDiscord to DISCORD_URL,
            binding.btnCommunityTelegram to TELEGRAM_URL,
            binding.btnCommunityReddit to REDDIT_URL
        ).forEach { (button, url) ->
            button.setOnClickListener {
                openUrl(activity, url)
                dialog.dismiss()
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
}
