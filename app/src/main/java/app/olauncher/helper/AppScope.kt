package app.olauncher.helper

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Process-wide scope for work that must outlive a screen, such as the Undo
 * action of [UndoMessage], whose message stays for five seconds after a
 * fragment view is gone. Runs on [Dispatchers.IO]; callers return to the main
 * thread before touching views.
 */
object AppScope {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}
