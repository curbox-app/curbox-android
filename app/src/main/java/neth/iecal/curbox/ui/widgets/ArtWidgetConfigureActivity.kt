package neth.iecal.curbox.ui.widgets

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.DialogArtWidgetBinding
import neth.iecal.curbox.ui.views.dots.DotArt

/** Lets the user pick the picture on an art widget, and if today's screen time shows on it. */
class ArtWidgetConfigureActivity : AppCompatActivity() {

    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private lateinit var config: ArtWidgetConfig
    private var screenTime = ""
    private var dialog: AlertDialog? = null
    private var previewJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Leaving without a choice takes a widget that is being added off the home screen again.
        setResult(RESULT_CANCELED)
        widgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        lifecycleScope.launch {
            config = ArtWidgetConfig.load(applicationContext, widgetId)
            screenTime = withContext(Dispatchers.IO) {
                try {
                    WidgetUsage.todayTotal(applicationContext)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Could not read today's usage", e)
                    ""
                }
            }
            showDialog()
        }
    }

    private fun showDialog() {
        val binding = DialogArtWidgetBinding.inflate(layoutInflater)
        for (art in DotArt.values()) {
            val chip = layoutInflater.inflate(R.layout.item_focus_group_chip, binding.artChips, false) as Chip
            chip.id = View.generateViewId()
            chip.tag = art
            chip.text = getString(art.title)
            binding.artChips.addView(chip)
            if (art == config.art) binding.artChips.check(chip.id)
        }
        binding.artChips.setOnCheckedStateChangeListener { group, checkedIds ->
            val art = checkedIds.firstOrNull()?.let { group.findViewById<Chip>(it).tag as DotArt }
                ?: return@setOnCheckedStateChangeListener
            config = config.copy(art = art)
            showPreview(binding)
        }
        binding.showScreenTime.isChecked = config.showScreenTime
        binding.showScreenTime.setOnCheckedChangeListener { _, isChecked ->
            config = config.copy(showScreenTime = isChecked)
            showPreview(binding)
        }
        showPreview(binding)

        dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.art_widget_pick_title)
            .setView(binding.root)
            .setPositiveButton(R.string.done) { _, _ -> save() }
            .setNegativeButton(R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun save() {
        ArtWidgetConfig.save(this, widgetId, config)
        ArtWidgetProvider.refresh(this, intArrayOf(widgetId))
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        finish()
    }

    /** Draws the widget as it will look, and fades it in over the one before. */
    private fun showPreview(binding: DialogArtWidgetBinding) {
        val shown = config
        val frame = binding.preview
        val size = frame.layoutParams.width
        previewJob?.cancel()
        previewJob = lifecycleScope.launch {
            val views = withContext(Dispatchers.Default) {
                try {
                    ArtWidgetProvider.views(applicationContext, shown, size, size, screenTime)
                } catch (e: OutOfMemoryError) {
                    Log.w(TAG, "Not enough memory for ${shown.art.id}", e)
                    null
                }
            } ?: return@launch
            val before = (0 until frame.childCount).map(frame::getChildAt)
            // Not this activity, which would swap in AppCompat views that a widget cannot fill in.
            val next = views.apply(applicationContext, frame)
            next.alpha = 0f
            frame.addView(next)
            next.animate().alpha(1f).setDuration(FADE_MS).withEndAction { before.forEach(frame::removeView) }.start()
        }
    }

    override fun onDestroy() {
        dialog?.dismiss()
        dialog = null
        super.onDestroy()
    }

    private companion object {
        const val TAG = "ArtWidgetConfigure"
        const val FADE_MS = 180L
    }
}
