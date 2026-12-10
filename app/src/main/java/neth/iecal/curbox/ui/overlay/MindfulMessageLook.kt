package neth.iecal.curbox.ui.overlay

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.MindfulMessageConfig

/**
 * Draws a mindful message into a view made from R.layout.mindfulmsg_overlay. The overlay, its
 * preview in settings and the screen for moving it all use this, so they always match.
 */
object MindfulMessageLook {
    private const val PADDING_PX = 32
    private const val PICTURE_GAP_DP = 8
    private const val PICTURE_CORNER_DP = 12

    fun style(root: View, config: MindfulMessageConfig) {
        val density = root.resources.displayMetrics.density
        root.setBackgroundColor(argb(config.bgOpacity, config.bgColor))
        root.setPadding(PADDING_PX, PADDING_PX, PADDING_PX, PADDING_PX)

        root.findViewById<TextView>(R.id.mindful_txt).apply {
            textSize = config.textSize
            setTextColor(argb(config.textOpacity, config.textColor))
        }

        root.findViewById<ImageView>(R.id.mindful_img).apply {
            val sizePx = (config.pictureSize * density).toInt()
            // Changing the limits alone does not measure the picture again.
            if (maxWidth != sizePx || maxHeight != sizePx) {
                maxWidth = sizePx
                maxHeight = sizePx
                requestLayout()
            }
            imageAlpha = config.pictureOpacity.coerceIn(0, 100) * 255 / 100
            val corner = PICTURE_CORNER_DP * density
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, corner)
                }
            }
            clipToOutline = true
        }
    }

    /** A blank message with a picture shows only the picture. */
    fun show(root: View, text: CharSequence, picture: Bitmap?) {
        val textView = root.findViewById<TextView>(R.id.mindful_txt)
        val imageView = root.findViewById<ImageView>(R.id.mindful_img)

        if ((imageView.drawable as? BitmapDrawable)?.bitmap !== picture) {
            imageView.setImageBitmap(picture)
        }
        imageView.isVisible = picture != null
        if (textView.text.toString() != text.toString()) textView.text = text
        textView.isVisible = picture == null || text.isNotBlank()

        val gap = if (textView.isVisible) {
            (PICTURE_GAP_DP * root.resources.displayMetrics.density).toInt()
        } else {
            0
        }
        val params = imageView.layoutParams as ViewGroup.MarginLayoutParams
        if (params.bottomMargin != gap) {
            params.bottomMargin = gap
            imageView.layoutParams = params
        }
    }

    private fun argb(opacityPercent: Int, color: Int): Int = Color.argb(
        opacityPercent * 255 / 100,
        (color shr 16) and 0xFF,
        (color shr 8) and 0xFF,
        color and 0xFF
    )
}
