package app.olauncher.ui.lists

/**
 * Context-free rule for the pinned Back row on the list detail screen. The
 * launcher's status bar can be hidden (`Prefs.showStatusBar`), in which case
 * the status-bar inset is zero; a display cutout can still take the top edge
 * (notably in landscape), so the row starts below whichever inset is taller.
 * Side system bars and cutouts likewise widen the row's base padding.
 */
object DetailTopInset {
    /** Distance from the window top to the Back row, in px. */
    fun top(statusBarTopPx: Int, cutoutTopPx: Int): Int =
        maxOf(statusBarTopPx, cutoutTopPx).coerceAtLeast(0)

    /** Horizontal padding of the pinned row, in px, including its 12dp base. */
    data class Horizontal(val left: Int, val right: Int)

    /**
     * Adds the larger of the side system-bar and cutout insets to each side of
     * [basePaddingPx]. Both sides are recomputed on every insets dispatch, so
     * repeated dispatches cannot stack padding onto the base.
     */
    fun horizontal(
        basePaddingPx: Int,
        barsLeftPx: Int,
        cutoutLeftPx: Int,
        barsRightPx: Int,
        cutoutRightPx: Int,
    ): Horizontal = Horizontal(
        left = basePaddingPx + maxOf(barsLeftPx, cutoutLeftPx).coerceAtLeast(0),
        right = basePaddingPx + maxOf(barsRightPx, cutoutRightPx).coerceAtLeast(0),
    )
}
