package app.olauncher.ui

import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import java.time.LocalDate
import app.olauncher.R
import app.olauncher.helper.AppScope
import app.olauncher.helper.UndoMessage
import app.olauncher.lists.Lists
import app.olauncher.lists.ListsStore
import app.olauncher.lists.applyListsUpdate
import app.olauncher.ui.today.cards.ListsCardLines
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "HomeFragmentListsLine"

private fun HomeFragment.listsStore() = ListsStore(requireContext())

/**
 * Shows the next open Inbox item (first due, else first undated) as one line, or a
 * Lists hint when the Inbox is empty so the line still opens the Lists screen.
 * Hidden while the home Notes setting is off. The store is read off the main thread.
 */
internal fun HomeFragment.populateListsLine() {
    if (_binding == null) return
    if (!prefs.homeNotes) {
        binding.noteRow.isVisible = false
        return
    }
    val store = listsStore()
    noteLineJob?.cancel()
    noteLineJob = viewLifecycleOwner.lifecycleScope.launch {
        val state = withContext(Dispatchers.IO) { store.read() }
        if (_binding == null) return@launch
        val lines = ListsCardLines.select(state, LocalDate.now())
        val item = lines.home
        val text = getString(R.string.note_home_line, item?.title ?: getString(R.string.lists_title))
        // Skip unchanged text: the line is a live region and would be re-announced every second.
        if (binding.noteLine.text.toString() != text) binding.noteLine.text = text
        val more = ListsCardLines.moreText((lines.inboxOpenCount - 1).coerceAtLeast(0), getString(R.string.note_home_more))
        binding.noteMore.text = more
        binding.noteMore.isVisible = item != null && more != null
        binding.noteRow.isVisible = true
    }
}

/** Tap on the line: tick the shown Inbox item with Undo, or open Lists when there is none. */
internal fun HomeFragment.markTopListsItemDone() {
    val store = listsStore()
    val appContext = requireContext().applicationContext
    viewLifecycleOwner.lifecycleScope.launch {
        val state = withContext(Dispatchers.IO) { store.read() }
        val item = ListsCardLines.select(state, LocalDate.now()).home
        if (item == null) {
            openLists()
            return@launch
        }
        val ticked = withContext(Dispatchers.IO) {
            applyListsUpdate(store, appContext, TAG) { s ->
                Lists.markDoneOnce(s, item.id, System.currentTimeMillis())
            }
        }
        if (!ticked) return@launch
        populateListsLine()
        UndoMessage.show(activity, getString(R.string.lists_undo_item_done)) {
            AppScope.scope.launch {
                applyListsUpdate(store, appContext, TAG) { s ->
                    Lists.undoDoneOnce(s, item.id, System.currentTimeMillis())
                }
                withContext(Dispatchers.Main) { populateListsLine() }
            }
        }
    }
}

/** Opens the Lists overview from the home line. */
internal fun HomeFragment.openLists() {
    try {
        findNavController().navigate(R.id.action_global_listsFragment)
    } catch (e: Exception) {
        android.util.Log.w("HomeFragment", "openLists failed", e)
    }
}
