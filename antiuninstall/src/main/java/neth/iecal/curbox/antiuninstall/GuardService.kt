package neth.iecal.curbox.antiuninstall

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings

/**
 * Keeps this process alive so it can react the moment Curbox's accessibility switch is turned off,
 * or the locked Private DNS is changed.
 */
class GuardService : Service() {
    private val handler = Handler(Looper.getMainLooper())

    private val accessibilityObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            Protection.keepAccessibilityOn(this@GuardService)
        }
    }

    private val dnsObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            Protection.keepDnsLocked(this@GuardService)
        }
    }

    // Protects Curbox and the other picked apps right away when they are installed after this app,
    // and unpauses the apps Curbox paused once it is uninstalled.
    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val pkg = intent.data?.schemeSpecificPart ?: return
            if (pkg in Protection.CURBOX_PACKAGES || pkg in Lock.apps(context)) {
                Protection.apply(context)
            }
        }
    }

    private val heartbeat = object : Runnable {
        override fun run() {
            Protection.keepAccessibilityOn(this@GuardService)
            Protection.keepDnsLocked(this@GuardService)
            Lock.tick(this@GuardService)
            handler.postDelayed(this, HEARTBEAT_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        startInForeground()
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
            false,
            accessibilityObserver
        )
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED),
            false,
            accessibilityObserver
        )
        listOf(PrivateDns.SETTING_MODE, PrivateDns.SETTING_HOST).forEach { name ->
            contentResolver.registerContentObserver(Settings.Global.getUriFor(name), false, dnsObserver)
        }
        registerReceiver(packageReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED)
            addDataScheme("package")
        })
        handler.post(heartbeat)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Protection.isDeviceOwner(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Started again after every lock and unlock, so the notification says which it is.
        startInForeground()
        Protection.apply(this)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(heartbeat)
        contentResolver.unregisterContentObserver(accessibilityObserver)
        contentResolver.unregisterContentObserver(dnsObserver)
        runCatching { unregisterReceiver(packageReceiver) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startInForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.guard_channel),
                NotificationManager.IMPORTANCE_MIN
            )
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(
                getString(if (Lock.isLocked(this)) R.string.guard_notification else R.string.guard_notification_unlocked)
            )
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val CHANNEL_ID = "guard"
        private const val NOTIFICATION_ID = 1
        private const val HEARTBEAT_MS = 60_000L

        fun start(context: Context) {
            if (!Protection.isDeviceOwner(context)) return
            context.startForegroundService(Intent(context, GuardService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, GuardService::class.java))
        }
    }
}
