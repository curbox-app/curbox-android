package neth.iecal.curbox.data.models

data class BrowserUrlBarInfo(
    val displayUrlBarId: String,
    // Sheets that show their own site over the page, such as Chrome's "Preview page".
    // Checked first, because the URL bar behind them can still be found.
    val overlayUrlBarIds: List<String> = emptyList(),
)
