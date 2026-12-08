package neth.iecal.curbox.ui.fragments.main.focus.achievement

import android.Manifest
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.DialogSavedFocusCardBinding
import neth.iecal.curbox.ui.PermissionDisclosure

/** Shows one saved focus card full screen. A video card loops. */
class SavedFocusCardDialog : DialogFragment() {

    private var _binding: DialogSavedFocusCardBinding? = null
    private val binding get() = _binding!!
    private var card: SavedFocusCards.SavedCard? = null

    private val storagePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) saveToGallery() else Toast.makeText(requireContext(), R.string.focus_card_storage_denied, Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_FRAME, R.style.Theme_Curbox_AchievementDialog)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = DialogSavedFocusCardBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.let { window ->
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
        _binding?.video?.start()
    }

    override fun onStop() {
        _binding?.video?.pause()
        super.onStop()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val found = SavedFocusCards.find(requireContext(), requireArguments().getString(ARG_ID).orEmpty())
        if (found == null) {
            dismiss()
            return
        }
        card = found

        ViewCompat.setOnApplyWindowInsetsListener(binding.content) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val base = (20 * resources.displayMetrics.density).toInt()
            v.setPadding(base + bars.left, base / 2 + bars.top, base + bars.right, base / 2 + bars.bottom)
            insets
        }

        if (found.isVideo) {
            binding.video.visibility = View.VISIBLE
            binding.video.setVideoPath(found.media.path)
            binding.video.setOnPreparedListener { player ->
                player.isLooping = true
                player.setVolume(0f, 0f)
                binding.video.start()
            }
        } else {
            binding.image.visibility = View.VISIBLE
            viewLifecycleOwner.lifecycleScope.launch {
                val bitmap = withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(found.media.path) }.getOrNull() }
                _binding?.image?.setImageBitmap(bitmap)
            }
        }

        TooltipCompat.setTooltipText(binding.gallery, getString(R.string.focus_card_save_gallery))
        binding.close.setOnClickListener { dismiss() }
        binding.share.setOnClickListener { FocusCardShare.send(this, found.media, found.isVideo, found.focusMs) }
        binding.gallery.setOnClickListener { saveToGallery() }
        binding.delete.setOnClickListener { confirmDelete(found) }
    }

    override fun onDestroyView() {
        _binding?.video?.stopPlayback()
        super.onDestroyView()
        _binding = null
    }

    private fun saveToGallery() {
        val saved = card ?: return
        if (FocusCardGallery.needsPermission(requireContext())) {
            PermissionDisclosure.SAVE_TO_GALLERY.show(requireContext()) {
                storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
            return
        }
        val context = requireContext().applicationContext
        binding.gallery.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { FocusCardGallery.save(context, saved.media, saved.isVideo) }
                Toast.makeText(context, R.string.focus_card_saved_gallery, Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(context).logNonFatalError(e)
                Toast.makeText(context, R.string.focus_card_save_failed, Toast.LENGTH_SHORT).show()
            } finally {
                _binding?.gallery?.isEnabled = true
            }
        }
    }

    private fun confirmDelete(saved: SavedFocusCards.SavedCard) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.focus_saved_card_delete_title)
            .setMessage(R.string.focus_saved_card_delete_message)
            .setPositiveButton(R.string.delete) { _, _ ->
                _binding?.video?.stopPlayback()
                SavedFocusCards.delete(saved)
                (parentFragment as? SavedFocusCardsFragment)?.reload()
                dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    companion object {
        const val TAG = "saved_focus_card"
        private const val ARG_ID = "card_id"

        fun newInstance(id: String) = SavedFocusCardDialog().apply {
            arguments = Bundle().apply { putString(ARG_ID, id) }
        }
    }
}
