package app.olauncher.ui

import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import app.olauncher.R
import app.olauncher.lists.HomeListsLine
import app.olauncher.lists.HomeListsLineLaunchGate
import app.olauncher.lists.ListsStore
import app.olauncher.ui.lists.ListsFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun HomeFragment.listsStore() = ListsStore(requireContext())

/**
 * Shows one chosen list, Shopping by default, with its own open item count.
 * Hidden while the home Lists-line setting is off. The store is read off the
 * main thread; a missing or deleted choice only falls back in memory, so a
 * later sync can bring the chosen list back.
 */
internal fun HomeFragment.populateListsLine() {
    if (_binding == null) return
    if (!prefs.homeNotes) {
        binding.noteRow.isVisible = false
        return
    }
    val store = listsStore()
    val chosenId = prefs.homeListsId
    noteLineJob?.cancel()
    noteLineJob = viewLifecycleOwner.lifecycleScope.launch {
        val state = withContext(Dispatchers.IO) { store.read() }
        if (_binding == null) return@launch
        val line = HomeListsLine.select(state, chosenId, getString(R.string.lists_title))
        val text = line.text(
            withCount = { title, count -> getString(R.string.home_lists_line_count, title, count) },
            plain = { title -> getString(R.string.home_lists_line, title) },
        )
        val spoken = line.spoken(
            withCount = { title, count ->
                resources.getQuantityString(R.plurals.home_lists_line_count_cd, count, title, count)
            },
            noOpen = { title -> getString(R.string.home_lists_line_empty_cd, title) },
        )
        // The line is a live region: writing unchanged text or description would
        // make TalkBack re-announce it on every refresh.
        if (binding.noteLine.text.toString() != text) binding.noteLine.text = text
        if (binding.noteLine.contentDescription?.toString() != spoken) {
            binding.noteLine.contentDescription = spoken
        }
        binding.noteRow.isVisible = true
    }
}

/**
 * Tap on the line: go through the Lists overview to the chosen list's detail.
 * That leaves the back stack home → lists → detail, so both the pinned Back
 * button and the system gesture land on the overview first.
 */
internal fun HomeFragment.openChosenList() {
    if (_binding == null || !listsLineLaunchGate.tryLaunch()) return
    val store = listsStore()
    val chosenId = prefs.homeListsId
    viewLifecycleOwner.lifecycleScope.launch {
        val state = withContext(Dispatchers.IO) { store.read() }
        if (_binding == null) return@launch
        val line = HomeListsLine.select(state, chosenId, getString(R.string.lists_title))
        openLists(line.listId)
    }
}

/** Opens the Lists overview from the home line, optionally with a list to open once. */
internal fun HomeFragment.openLists(listId: String? = null) {
    val args = listId?.let { bundleOf(ListsFragment.ARG_LIST_ID to it) }
    try {
        findNavController().navigate(R.id.action_global_listsFragment, args)
    } catch (e: Exception) {
        listsLineLaunchGate.reset()
        android.util.Log.w("HomeFragment", "openLists failed", e)
    }
}
