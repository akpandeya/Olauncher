package app.olauncher.lists

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException

/**
 * Persists one [ListsStore.update] and then asks for a sync, turning any
 * storage failure into `false` instead of crashing the UI. A
 * [CancellationException] is rethrown so coroutine cancellation still
 * propagates. Callers run this off the main thread (it does file IO) and use
 * the result to skip follow-up work, such as offering Undo when the write did
 * not land.
 */
fun applyListsUpdate(
    store: ListsStore,
    context: Context,
    tag: String,
    transform: (ListsState) -> ListsState,
): Boolean {
    val outcome = runCatching {
        store.update(transform)
        ListsSync.requestSoon(context)
    }
    val failure = outcome.exceptionOrNull() ?: return true
    if (failure is CancellationException) throw failure
    Log.w(tag, "Lists update failed", failure)
    return false
}
