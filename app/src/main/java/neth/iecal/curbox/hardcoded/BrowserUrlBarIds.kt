package neth.iecal.curbox.hardcoded

import neth.iecal.curbox.data.models.BrowserUrlBarInfo

val URL_BAR_ID_LIST = mapOf(
    // Chromium / Blink Engine Browsers
    "app.vanadium.browser" to BrowserUrlBarInfo(
        displayUrlBarId = "app.vanadium.browser:id/url_bar",
        // Untested: assumed to match Chrome's "Preview page" sheet
        overlayUrlBarIds = listOf("app.vanadium.browser:id/origin"),
    ),
    "com.android.chrome" to BrowserUrlBarInfo(
        displayUrlBarId = "com.android.chrome:id/url_bar",
        // "Preview page" from a link's long press menu
        overlayUrlBarIds = listOf("com.android.chrome:id/origin"),
    ),
    "com.brave.browser" to BrowserUrlBarInfo(
        displayUrlBarId = "com.brave.browser:id/url_bar",
        // Untested: assumed to match Chrome's "Preview page" sheet
        overlayUrlBarIds = listOf("com.brave.browser:id/origin"),
    ),
    "com.opera.browser" to BrowserUrlBarInfo(
        displayUrlBarId = "com.opera.browser:id/url_field",
        // Untested: assumed to match Chrome's "Preview page" sheet
        overlayUrlBarIds = listOf("com.opera.browser:id/origin"),
    ),
    "com.vivaldi.browser" to BrowserUrlBarInfo(
        displayUrlBarId = "com.vivaldi.browser:id/url_bar",
        // Untested: assumed to match Chrome's "Preview page" sheet
        overlayUrlBarIds = listOf("com.vivaldi.browser:id/origin"),
    ),
    "foundation.e.browser" to BrowserUrlBarInfo(
        displayUrlBarId = "foundation.e.browser:id/url_bar",
        // Untested: assumed to match Chrome's "Preview page" sheet
        overlayUrlBarIds = listOf("foundation.e.browser:id/origin"),
    ),
    "io.github.jqssun.helium" to BrowserUrlBarInfo(
        displayUrlBarId = "io.github.jqssun.helium:id/url_bar",
        // Untested: assumed to match Chrome's "Preview page" sheet
        overlayUrlBarIds = listOf("io.github.jqssun.helium:id/origin"),
    ),
    "org.barebrowser" to BrowserUrlBarInfo(
        displayUrlBarId = "org.barebrowser:id/url_bar",
        // Untested: assumed to match Chrome's "Preview page" sheet
        overlayUrlBarIds = listOf("org.barebrowser:id/origin"),
    ),
    "org.calyxos.chromium" to BrowserUrlBarInfo(
        displayUrlBarId = "org.calyxos.chromium:id/url_bar",
        // Untested: assumed to match Chrome's "Preview page" sheet
        overlayUrlBarIds = listOf("org.calyxos.chromium:id/origin"),
    ),
    "org.cromite.cromite" to BrowserUrlBarInfo(
        displayUrlBarId = "org.cromite.cromite:id/url_bar",
        // Untested: assumed to match Chrome's "Preview page" sheet
        overlayUrlBarIds = listOf("org.cromite.cromite:id/origin"),
    ),
    "io.dioide.aerium" to BrowserUrlBarInfo(
        displayUrlBarId = "io.dioide.aerium:id/url_bar",
        // Untested: assumed to match Chrome's "Preview page" sheet
        overlayUrlBarIds = listOf("io.dioide.aerium:id/origin"),
    ),

    // Gecko / GeckoView Engine Browsers (Firefox)
    "io.github.forkmaintainers.iceraven" to BrowserUrlBarInfo(
        displayUrlBarId = "ADDRESSBAR_URL_BOX",
    ),
    "net.waterfox.android.release" to BrowserUrlBarInfo(
        displayUrlBarId = "ADDRESSBAR_URL_BOX",
    ),
    "org.ironfoxoss.ironfox" to BrowserUrlBarInfo(
        displayUrlBarId = "ADDRESSBAR_URL_BOX",
    ),
    "org.mozilla.fennec_fdroid" to BrowserUrlBarInfo(
        displayUrlBarId = "ADDRESSBAR_URL_BOX",
    ),
    "org.mozilla.firefox" to BrowserUrlBarInfo(
        displayUrlBarId = "ADDRESSBAR_URL_BOX",
    ),
    "org.mozilla.focus" to BrowserUrlBarInfo(
        displayUrlBarId = "org.mozilla.focus:id/mozac_browser_toolbar_url_view",
    ),
)
