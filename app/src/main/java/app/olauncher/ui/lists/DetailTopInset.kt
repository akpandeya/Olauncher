package app.olauncher.ui.lists

/**
 * Context-free rule for the pinned Back row on the list detail screen. The
 * launcher's status bar can be hidden (`Prefs.showStatusBar`), in which case
 * the status-bar inset is zero; a display cutout can still take the top edge
 * (notably in landscape), so the row starts below whichever inset is taller.
 */
object DetailTopInset {
    /** Distance from the window top to the Back row, in px. */
    fun top(statusBarTopPx: Int, cutoutTopPx: Int): Int =
        maxOf(statusBarTopPx, cutoutTopPx).coerceAtLeast(0)
}
