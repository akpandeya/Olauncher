package app.olauncher.lists

import android.content.Context

/**
 * Entry point for pushing Lists changes to the paired server. Sync itself is
 * wired in a later change; this stub lets every mutation call the same hook
 * now so the call sites do not need to change when the real sync lands.
 */
object ListsSync {

    /** Asks for a sync soon. A no-op while sync is not wired up yet. */
    fun requestSoon(context: Context) {
        // Intentionally empty: the sync worker is added by a later change.
    }
}
