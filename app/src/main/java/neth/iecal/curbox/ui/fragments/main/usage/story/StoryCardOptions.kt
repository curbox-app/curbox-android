package neth.iecal.curbox.ui.fragments.main.usage.story

import androidx.annotation.StringRes
import com.google.android.material.color.MaterialColors
import neth.iecal.curbox.R

/** What the card shows under its picture. Names are stored, so do not rename them. */
enum class StoryCardDetail(@StringRes val label: Int, /** The days it covers, or 0 for the picked period. */ val days: Int = 0) {
    TOTAL(R.string.story_card_detail_total),
    TOP_APPS(R.string.story_card_detail_top_apps),
    ATTENTION(R.string.breakdown_tile_per_video),
    TOP_SITES(R.string.story_card_detail_top_sites),
    THREE_DAYS(R.string.story_card_detail_three_days, days = 3),
    WEEK(R.string.story_card_detail_week, days = 7),

    // Only on focus cards.
    FOCUS_OVERVIEW(R.string.focus_stats_overview),
    FOCUS_CHART(R.string.story_card_detail_chart),
    FOCUS_HOURS(R.string.focus_stats_time_of_day),
    FOCUS_GROUPS(R.string.story_card_detail_top_groups);

    val isFocus get() = this == FOCUS_OVERVIEW || this == FOCUS_CHART || this == FOCUS_HOURS || this == FOCUS_GROUPS
}

/** Flat colors that go together. Names are stored, so do not rename them. */
enum class StoryCardPalette(@StringRes val label: Int, val paper: Int, val ink: Int, val accent: Int) {
    NIGHT(R.string.story_card_color_night, 0xFF15172A.toInt(), 0xFFF3EAD7.toInt(), 0xFFF4B94F.toInt()),
    FOREST(R.string.story_card_color_forest, 0xFF10241C.toInt(), 0xFFF1ECDC.toInt(), 0xFF9BD08A.toInt()),
    MILK(R.string.story_card_color_milk, 0xFFF4F2EC.toInt(), 0xFF1D1C1A.toInt(), 0xFF2F4BC7.toInt()),
    BLUSH(R.string.story_card_color_blush, 0xFFF7D9D6.toInt(), 0xFF4A1525.toInt(), 0xFFB92B48.toInt()),
    BUTTER(R.string.story_card_color_butter, 0xFFF9E3A2.toInt(), 0xFF3B2314.toInt(), 0xFFD84F2A.toInt()),
    SAGE(R.string.story_card_color_sage, 0xFFCBD5B5.toInt(), 0xFF1F3327.toInt(), 0xFF2F5D46.toInt()),
    SKY(R.string.story_card_color_sky, 0xFFBCD8EC.toInt(), 0xFF14304F.toInt(), 0xFF1F5AA6.toInt());

    val hasLightInk get() = MaterialColors.isColorLight(ink)
}
