package neth.iecal.curbox.antiuninstall

import android.accounts.AbstractAccountAuthenticator
import android.accounts.Account
import android.accounts.AccountAuthenticatorResponse
import android.accounts.AccountManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder

/**
 * A throwaway account that makes Android look at the signed in accounts again during setup.
 *
 * Since Android 14, the device owner check does not read the accounts each time. It remembers
 * whether any were signed in and only looks again after an account is added or removed. Turning
 * the account apps off is neither, so their accounts would keep blocking setup. Adding and removing
 * this account makes Android look again, and this time it skips the accounts of the apps that are off.
 *
 * The account type only exists during setup, so it never shows up in the system's add account list.
 */
object SetupAccount {
    private fun component(context: Context) = ComponentName(context, SetupAccountService::class.java)

    private fun account(context: Context) =
        Account(context.getString(R.string.app_name), context.getString(R.string.setup_account_type))

    fun isOn(context: Context) =
        context.packageManager.getComponentEnabledSetting(component(context)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /** Android picks up the account type about a second later. Until then [nudge] does nothing. */
    fun start(context: Context) = setOn(context, true)

    fun finish(context: Context) {
        if (!isOn(context)) return
        try {
            AccountManager.get(context).removeAccountExplicitly(account(context))
        } catch (_: SecurityException) {
        }
        setOn(context, false)
    }

    fun nudge(context: Context) {
        val accountManager = AccountManager.get(context)
        val account = account(context)
        try {
            accountManager.addAccountExplicitly(account, null, null)
            accountManager.removeAccountExplicitly(account)
        } catch (_: SecurityException) {
            // Android has not picked up the account type yet.
        }
    }

    private fun setOn(context: Context, on: Boolean) {
        context.packageManager.setComponentEnabledSetting(
            component(context),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            PackageManager.DONT_KILL_APP
        )
    }
}

/** Declares the [SetupAccount] type. Android requires it, but nothing ever signs in through it. */
class SetupAccountService : Service() {
    private val authenticator by lazy { Authenticator(this) }

    override fun onBind(intent: Intent?): IBinder = authenticator.iBinder

    private class Authenticator(context: Context) : AbstractAccountAuthenticator(context) {
        override fun editProperties(response: AccountAuthenticatorResponse?, accountType: String?): Bundle =
            throw UnsupportedOperationException()

        override fun addAccount(
            response: AccountAuthenticatorResponse?,
            accountType: String?,
            authTokenType: String?,
            requiredFeatures: Array<out String>?,
            options: Bundle?
        ): Bundle = throw UnsupportedOperationException()

        override fun confirmCredentials(
            response: AccountAuthenticatorResponse?,
            account: Account?,
            options: Bundle?
        ): Bundle = throw UnsupportedOperationException()

        override fun getAuthToken(
            response: AccountAuthenticatorResponse?,
            account: Account?,
            authTokenType: String?,
            options: Bundle?
        ): Bundle = throw UnsupportedOperationException()

        override fun getAuthTokenLabel(authTokenType: String?): String = throw UnsupportedOperationException()

        override fun updateCredentials(
            response: AccountAuthenticatorResponse?,
            account: Account?,
            authTokenType: String?,
            options: Bundle?
        ): Bundle = throw UnsupportedOperationException()

        override fun hasFeatures(
            response: AccountAuthenticatorResponse?,
            account: Account?,
            features: Array<out String>?
        ): Bundle = throw UnsupportedOperationException()
    }
}
