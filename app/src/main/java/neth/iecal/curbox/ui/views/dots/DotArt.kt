package neth.iecal.curbox.ui.views.dots

import android.content.Context
import androidx.annotation.StringRes
import neth.iecal.curbox.R
import neth.iecal.curbox.utils.AsciiArt
import java.time.LocalTime

/** The pictures that can live behind the usage stats. The id is stored in settings, so never change it. */
enum class DotArt(
    val id: String,
    @StringRes val title: Int,
    /** If its dots make light and shade, which takes other dots on a dark screen than on a light one. */
    val isShaded: Boolean = false
) {
    ANGEL("ascii_god", R.string.usage_art_angel),
    BONES("ascii_bones", R.string.usage_art_bones, isShaded = true),
    BLACK_HOLE("ascii_blackhole", R.string.usage_art_black_hole),
    GALAXY("ascii_space", R.string.usage_art_galaxy),
    SATURN("ascii_saturn", R.string.usage_art_saturn),
    FLOWER("ascii_flower", R.string.usage_art_flower),
    LILIES("ascii_coolflower", R.string.usage_art_lilies),
    LOTUS("ascii_lotus", R.string.usage_art_lotus),
    TULIPS("ascii_hello", R.string.usage_art_tulips),
    JELLYFISH("ascii_jellyfish", R.string.usage_art_jellyfish);

    /** Reads and prepares the picture, for light dots on a dark screen or the other way around. Too slow for the main thread. */
    internal fun load(context: Context, lightDots: Boolean): DotPicture {
        fun drawing() = AsciiArt.load(context, id)
        fun shaded() = if (lightDots) drawing() else AsciiArt.load(context, "${id}_ink")
        return when (this) {
            ANGEL -> AngelPicture(DotShape.fromBraille(drawing()))
            BONES -> BonesPicture(DotDrawing(shaded(), AsciiArt.load(context, "${id}_light")), LocalTime.now().hour)
            BLACK_HOLE -> BlackHolePicture()
            GALAXY -> GalaxyPicture(DotShape.fromBraille(drawing()))
            SATURN -> SaturnPicture()
            FLOWER -> FlowerPicture(
                DotShape.fromBraille(drawing()), cell = 2.05f, rootX = 0.6f, rootY = 1f,
                blossoms = arrayOf(floatArrayOf(0.53f, 0.56f, 34f))
            )
            LILIES -> FlowerPicture(
                DotShape.fromBraille(drawing()), cell = 2.05f, rootX = 0.5f, rootY = 1f,
                blossoms = arrayOf(
                    floatArrayOf(0.67f, 0.31f, 25f),
                    floatArrayOf(0.23f, 0.46f, 24f),
                    floatArrayOf(0.54f, 0.68f, 27f)
                )
            )
            LOTUS -> LotusPicture(DotShape.fromBraille(drawing()))
            TULIPS -> FlowerPicture(
                DotShape.bouquet(drawing()), cell = 1.95f, rootX = 0.5f, rootY = 1f,
                blossoms = arrayOf(
                    floatArrayOf(0.31f, 0.066f, 14f),
                    floatArrayOf(0.63f, 0.074f, 14f),
                    floatArrayOf(0.11f, 0.17f, 12f),
                    floatArrayOf(0.89f, 0.142f, 12f)
                )
            )
            JELLYFISH -> JellyfishPicture(DotShape.fromBraille(drawing()))
        }
    }

    companion object {
        fun find(id: String) = values().firstOrNull { it.id == id }
    }
}
