package neth.iecal.curbox

class Constants {
    companion object {
        // available modes for setting up anti-uninstall
        const val ANTI_UNINSTALL_PASSWORD_MODE = 1
        const val ANTI_UNINSTALL_TIMED_MODE = 2

        // available types of warning screen
        const val WARNING_SCREEN_MODE_VIEW_BLOCKER = 1
        const val WARNING_SCREEN_MODE_APP_BLOCKER = 2
        const val WARNING_SCREEN_MODE_KEYWORD_BLOCKER = 3
        const val WARNING_SCREEN_MODE_FOCUS_MODE = 4

    }
}