package neth.iecal.curbox.ui.fragments.main.focus.achievement

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.services.FocusBeatsStyle
import neth.iecal.curbox.services.FocusVideoService
import java.io.File

/**
 * Makes the finished file of a focus card, then shares or saves it. It runs apart from the card's screen, so a
 * video keeps being made when the user closes the card, turns the phone, or leaves Curbox, where
 * [FocusVideoService] keeps it going. The newest file is kept for its look, so sharing and then saving the
 * same card does not make it again. Called from the main thread only.
 */
object FocusCardMaker {

    enum class Action { SHARE, SAVE, GALLERY }

    /** Everything that changes the finished file. Two cards with the same look give the same file. */
    data class Look(
        val sessionEnd: Long,
        val theme: FocusAchievementCardView.Theme,
        val format: FocusAchievementCardView.Format,
        val panX: Float,
        val panY: Float,
        val zoom: Float,
        val rotation: Int,
        val photoUsesTimelapse: Boolean,
        val backgroundEnabled: Boolean,
        val photoVersion: Int,
        val isVideo: Boolean,
        val seconds: Int,
        val music: FocusBeatsStyle?
    )

    /**
     * What a timelapse video is made from. [card] is a copy that is not on screen, since it is drawn from
     * a background thread. [music] is the music already made for the card, if any.
     */
    class Video(
        val card: FocusAchievementCardView,
        val frames: List<FocusTimelapse.Frame>,
        val timeline: FocusTimelapse.Timeline,
        val music: TimelapseMusic?
    )

    /** [preview] is a still of the card. Without a [video], it is the finished image. */
    class Recipe(val look: Look, val achievement: FocusAchievement, val preview: Bitmap, val video: Video?)

    /**
     * [pending] are the actions waiting for the file of [look] or still running. [done] are the ones finished
     * for the card of [look]'s session. [shareWaiting] means the file is made and waits for the card to open
     * the share menu.
     */
    data class Status(
        val look: Look? = null,
        val isMaking: Boolean = false,
        val percent: Int = 0,
        val pending: Set<Action> = emptySet(),
        val done: Set<Action> = emptySet(),
        val shareWaiting: Boolean = false
    )

    class Shared(val file: File, val isVideo: Boolean, val focusMs: Long)

    private class Made(val look: Look, val achievement: FocusAchievement, val file: File, val preview: Bitmap)

    private class Release(val context: Context, val sessionEnd: Long, val clearTimelapse: Boolean)

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var making: Job? = null

    // Bumped by each new file and by cancel, so a job that was replaced never changes the status.
    @Volatile
    private var generation = 0
    private var made: Made? = null

    // Saves still copying the made file.
    private val copying = mutableSetOf<Action>()

    // Cards on screen. While one is, it opens the share menu itself.
    private var watchers = 0
    private var release: Release? = null

    /**
     * Runs [action] right away when the file of [look] is made, or once it is when it is being made.
     * Returns false when nothing for [look] exists yet, and [make] must be called.
     */
    fun runIfMade(context: Context, action: Action, look: Look): Boolean {
        val current = _status.value
        if (current.isMaking && current.look == look) {
            _status.update { it.copy(pending = it.pending + action) }
            return true
        }
        val ready = made?.takeIf { it.look == look && it.file.exists() } ?: return false
        if (action !in copying) perform(context.applicationContext, action, ready)
        return true
    }

    /** Makes the file of [recipe], then runs [action]. Replaces a file being made for another look. */
    fun make(context: Context, action: Action, recipe: Recipe) {
        val app = context.applicationContext
        val look = recipe.look
        making?.cancel()
        made = null
        val gen = ++generation
        _status.update {
            Status(
                look = look,
                isMaking = true,
                pending = copying + action,
                done = if (it.look?.sessionEnd == look.sessionEnd) it.done else emptySet()
            )
        }
        FocusVideoService.cancelReady(app)
        if (recipe.video != null) FocusVideoService.start(app)
        val job = scope.launch {
            try {
                val file = withContext(Dispatchers.Default) {
                    render(app, recipe) { percent ->
                        _status.update { if (gen == generation && it.isMaking) it.copy(percent = percent) else it }
                    }
                }
                if (gen != generation) {
                    file.delete()
                    return@launch
                }
                val result = Made(look, recipe.achievement, file, recipe.preview)
                made = result
                val actions = _status.value.pending - copying
                _status.update { it.copy(isMaking = false, percent = 100) }
                actions.forEach { perform(app, it, result) }
            } catch (e: CancellationException) {
                if (gen == generation) _status.update { it.copy(isMaking = false, pending = copying.toSet()) }
                throw e
            } catch (e: Exception) {
                // A replaced or cancelled job can fail while it stops, which the user does not need to hear about.
                if (gen == generation) {
                    CrashLogger(app).logNonFatalError(e)
                    val failed = _status.value.pending - copying
                    _status.update { it.copy(isMaking = false, pending = copying.toSet()) }
                    val message = if (failed == setOf(Action.SHARE)) R.string.focus_card_share_failed else R.string.focus_card_save_failed
                    Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
                }
            }
        }
        making = job
        // Only once the job has fully stopped, so the photos are never deleted while the encoder still reads them.
        job.invokeOnCompletion { scope.launch { releaseIfIdle() } }
    }

    /** Stops making the video. Actions waiting for it are dropped. */
    fun cancel() {
        if (!_status.value.isMaking) return
        generation++
        making?.cancel()
        _status.update { it.copy(isMaking = false, pending = copying.toSet()) }
    }

    /** Calls [onStatus] with each change while a card is on screen. That card opens the share menu for a made video. */
    suspend fun watch(onStatus: (Status) -> Unit) {
        watchers++
        try {
            status.collect(onStatus)
        } finally {
            watchers--
        }
    }

    /** The made file waiting for the card to share it, which is no longer waiting once taken. */
    fun takeShare(): Shared? {
        if (!_status.value.shareWaiting) return null
        _status.update { it.copy(shareWaiting = false) }
        val ready = made ?: return null
        return Shared(ready.file, ready.look.isVideo, ready.achievement.focusMs)
    }

    /**
     * The card of [sessionEnd] closed for good. What it made is forgotten, and with [clearTimelapse] its photos
     * are deleted, once nothing still needs them.
     */
    fun cardClosed(context: Context, sessionEnd: Long, clearTimelapse: Boolean) {
        release = Release(context.applicationContext, sessionEnd, clearTimelapse)
        releaseIfIdle()
    }

    private fun releaseIfIdle() {
        val pending = release ?: return
        if (_status.value.isMaking || making?.isCompleted == false || copying.isNotEmpty()) return
        release = null
        if (made?.look?.sessionEnd == pending.sessionEnd) made = null
        if (_status.value.look?.sessionEnd == pending.sessionEnd) _status.value = Status()
        if (pending.clearTimelapse) Thread { FocusTimelapse.clear(pending.context) }.start()
    }

    private fun perform(context: Context, action: Action, made: Made) {
        if (action == Action.SHARE) {
            _status.update { it.copy(pending = it.pending - action) }
            deliverShare(context, made)
            return
        }
        copying += action
        _status.update { it.copy(pending = it.pending + action) }
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (action == Action.SAVE) {
                        SavedFocusCards.save(context, made.achievement, made.file, made.look.isVideo, made.preview)
                    } else {
                        FocusCardGallery.save(context, made.file, made.look.isVideo)
                    }
                }
                _status.update { if (it.look?.sessionEnd == made.look.sessionEnd) it.copy(done = it.done + action) else it }
                val message = if (action == Action.SAVE) R.string.focus_card_saved else R.string.focus_card_saved_gallery
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
                Toast.makeText(context, R.string.focus_card_save_failed, Toast.LENGTH_SHORT).show()
            } finally {
                copying -= action
                _status.update { it.copy(pending = it.pending - action) }
                releaseIfIdle()
            }
        }
    }

    /**
     * Opens the share menu through the card when it is on screen, or straight away while Curbox is.
     * Otherwise a notification opens it, or the card does when it comes back.
     */
    private fun deliverShare(context: Context, made: Made) {
        when {
            watchers > 0 -> _status.update { it.copy(shareWaiting = true) }
            isCurboxOnScreen() -> try {
                context.startActivity(chooser(context, made).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
                Toast.makeText(context, R.string.focus_card_share_failed, Toast.LENGTH_SHORT).show()
            }
            NotificationManagerCompat.from(context).areNotificationsEnabled() ->
                FocusVideoService.notifyReady(context, chooser(context, made))
            else -> _status.update { it.copy(shareWaiting = true) }
        }
    }

    private fun chooser(context: Context, made: Made) =
        FocusCardShare.chooser(context, made.file, made.look.isVideo, made.achievement.focusMs)

    private fun isCurboxOnScreen(): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private suspend fun render(context: Context, recipe: Recipe, onPercent: (Int) -> Unit): File {
        val video = recipe.video
        val target = newShareFile(context, if (video != null) "mp4" else "png")
        try {
            if (video == null) {
                target.outputStream().use { recipe.preview.compress(Bitmap.CompressFormat.PNG, 100, it) }
                return target
            }
            val look = recipe.look
            // Seeded by the session, so the same choice always gives this card the same tune.
            val music = look.music?.let { style ->
                video.music?.takeIf { it.style == style && it.seconds == look.seconds }
                    ?: TimelapseMusic.render(style, look.seconds, recipe.achievement.endMs)
            }
            var shownPercent = -1
            FocusTimelapseExporter.export(video.card, video.frames, video.timeline, look.seconds, music, target) { done ->
                // Only whole percents are passed on, so the screen and notification are not flooded.
                val percent = (done * 100).toInt()
                if (percent != shownPercent) {
                    shownPercent = percent
                    onPercent(percent)
                }
            }
            return target
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }

    /** Only the newest card file is kept. */
    private fun newShareFile(context: Context, extension: String): File {
        val dir = File(context.cacheDir, "focus_cards").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        // A new name each time stops apps from showing a cached older card.
        return File(dir, "curbox_focus_${System.currentTimeMillis()}.$extension")
    }
}
