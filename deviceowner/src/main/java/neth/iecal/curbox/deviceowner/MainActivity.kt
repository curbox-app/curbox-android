package neth.iecal.curbox.deviceowner

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.view.View
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import neth.iecal.curbox.deviceowner.databinding.ActivityMainBinding
import neth.iecal.curbox.deviceowner.databinding.StepBinding

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var timer: ReleaseTimer
    private lateinit var adbTimer: ReleaseTimer
    private var released = false
    private val handler = Handler(Looper.getMainLooper())
    private val refreshLoop = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        timer = ReleaseTimer(this)
        adbTimer = ReleaseTimer(this, Protection.ADB_TIMER)

        binding.releaseButton.setOnClickListener {
            if (!timer.isRequested) {
                timer.request()
            } else if (timer.tick() == 0L) {
                timer.cancel()
                Protection.release(this)
                released = true
            }
            refresh()
        }
        binding.cancelButton.setOnClickListener {
            timer.cancel()
            refresh()
        }
        binding.adbButton.setOnClickListener {
            if (!Protection.isAdbLocked(this)) {
                // Making it stricter needs no wait.
                Protection.setAdbLocked(this, true)
            } else if (!adbTimer.isRequested) {
                adbTimer.request()
            } else if (adbTimer.tick() == 0L) {
                adbTimer.cancel()
                Protection.setAdbLocked(this, false)
            }
            refresh()
        }
        binding.adbCancelButton.setOnClickListener {
            adbTimer.cancel()
            refresh()
        }
    }

    override fun onResume() {
        super.onResume()
        GuardService.start(this)
        handler.post(refreshLoop)
    }

    override fun onPause() {
        handler.removeCallbacks(refreshLoop)
        super.onPause()
    }

    private fun refresh() {
        val isOwner = Protection.isDeviceOwner(this)
        val canWrite = Protection.canWriteSecureSettings(this)
        val curbox = Protection.installedCurbox(this)

        bindStep(binding.stepOwner, R.string.step_owner, isOwner, R.string.step_owner_help, R.string.command_owner)
        bindStep(binding.stepSecure, R.string.step_secure, canWrite, R.string.step_secure_help, R.string.command_secure)
        bindStep(binding.stepCurbox, R.string.step_curbox, curbox.isNotEmpty(), R.string.step_curbox_help, null)
        if (curbox.isNotEmpty()) {
            binding.stepCurbox.title.text = getString(R.string.step_curbox_found)
            binding.stepCurbox.help.visibility = View.VISIBLE
            binding.stepCurbox.help.text = curbox.joinToString("\n")
        }

        binding.status.text = getString(if (isOwner) R.string.status_on else R.string.status_off)
        binding.releaseSection.visibility = if (isOwner) View.VISIBLE else View.GONE
        binding.releasedText.visibility = if (released && !isOwner) View.VISIBLE else View.GONE
        refreshAdb()
        if (!isOwner) return

        if (!timer.isRequested) {
            binding.releaseText.text = getString(R.string.turn_off_help, describeWait(timer.waitMs))
            binding.releaseButton.text = getString(R.string.turn_off)
            binding.releaseButton.isEnabled = true
            binding.cancelButton.visibility = View.GONE
            return
        }
        val left = timer.tick()
        binding.releaseText.text =
            if (left == 0L) getString(R.string.ready) else getString(R.string.waiting, formatDuration(left))
        binding.releaseButton.text = getString(R.string.turn_off_now)
        binding.releaseButton.isEnabled = left == 0L
        binding.cancelButton.visibility = View.VISIBLE
    }

    private fun refreshAdb() {
        val locked = Protection.isAdbLocked(this)
        binding.adbSection.visibility =
            if (locked || Protection.canLockAdb(this)) View.VISIBLE else View.GONE
        binding.adbCancelButton.visibility = View.GONE
        binding.adbButton.isEnabled = true
        when {
            !locked -> {
                binding.adbText.text = getString(R.string.adb_off_help)
                binding.adbButton.text = getString(R.string.adb_turn_off)
            }
            !adbTimer.isRequested -> {
                binding.adbText.text = getString(R.string.adb_on_help, describeWait(adbTimer.waitMs))
                binding.adbButton.text = getString(R.string.adb_allow)
            }
            else -> {
                val left = adbTimer.tick()
                binding.adbText.text = if (left == 0L) {
                    getString(R.string.adb_ready)
                } else {
                    getString(R.string.adb_waiting, formatDuration(left))
                }
                binding.adbButton.text = getString(R.string.adb_allow_now)
                binding.adbButton.isEnabled = left == 0L
                binding.adbCancelButton.visibility = View.VISIBLE
            }
        }
    }

    private fun bindStep(
        step: StepBinding,
        @StringRes title: Int,
        done: Boolean,
        @StringRes help: Int,
        @StringRes command: Int?
    ) {
        step.title.text = getString(title)
        step.title.setCompoundDrawablesRelativeWithIntrinsicBounds(
            if (done) android.R.drawable.checkbox_on_background else android.R.drawable.checkbox_off_background,
            0, 0, 0
        )
        val showHelp = !done
        step.help.visibility = if (showHelp) View.VISIBLE else View.GONE
        step.help.text = getString(help)
        val showCommand = showHelp && command != null
        step.command.visibility = if (showCommand) View.VISIBLE else View.GONE
        step.copy.visibility = if (showCommand) View.VISIBLE else View.GONE
        if (command != null) {
            val text = getString(command)
            step.command.text = text
            step.copy.setOnClickListener {
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText(text, text))
                Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun describeWait(ms: Long): String {
        val hours = (ms / 3_600_000L).toInt()
        if (hours > 0) return resources.getQuantityString(R.plurals.hours, hours, hours)
        val minutes = (ms / 60_000L).toInt().coerceAtLeast(1)
        return resources.getQuantityString(R.plurals.minutes, minutes, minutes)
    }

    private fun formatDuration(ms: Long): String {
        val seconds = (ms + 999) / 1000
        return DateUtils.formatElapsedTime(seconds)
    }
}
