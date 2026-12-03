package app.olauncher.helper

/**
 * Decides whether MainActivity should pop back to the home screen when it leaves the
 * foreground (onUserLeaveHint / onStop).
 *
 * Starting another activity for a result (photo picker, document picker) also fires
 * onUserLeaveHint and usually onStop. Popping the calling fragment then destroys it, and its
 * activity-result callback is dropped, so the picked result never arrives.
 * A pending widget ID keeps that protection across the resumes between picker, bind and configure.
 *
 * The same holds while the Lists "Connect to sync" dialog is up: the user leaves to a password
 * manager and comes back, and popping would destroy the Lists fragment and cancel the sign-in
 * coroutine, leaving the dialog stuck on "Connecting…". Pressing Home still closes it.
 */
object HomeReturnPolicy {
    fun shouldPopToHome(
        isOnHome: Boolean,
        privateSpaceToggling: Boolean,
        awaitingActivityResult: Boolean,
        pendingWidgetId: Int = -1,
        connectDialogShowing: Boolean = false,
    ): Boolean =
        !isOnHome && !privateSpaceToggling && !awaitingActivityResult &&
            pendingWidgetId <= 0 && !connectDialogShowing
}
