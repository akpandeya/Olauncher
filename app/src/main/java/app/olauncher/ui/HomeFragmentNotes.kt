package app.olauncher.ui

import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import java.time.LocalDate
import app.olauncher.R
import app.olauncher.helper.AppScope
import app.olauncher.helper.Haptics
import app.olauncher.helper.Note
import app.olauncher.helper.NotesStore
import app.olauncher.helper.Notes
import app.olauncher.helper.UndoMessage
import app.olauncher.helper.createDialog
import app.olauncher.lists.Lists
import app.olauncher.lists.ListsStore
import app.olauncher.lists.applyListsUpdate
import app.olauncher.ui.today.cards.ListsCardLines
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "HomeFragmentNotes"

private fun HomeFragment.notesStore() = NotesStore({ prefs.notesJson }, { prefs.notesJson = it })

private fun HomeFragment.listsStore() = ListsStore(requireContext())

/**
 * Shows the next open Inbox item (first due, else first undated) as one line, or a
 * Lists hint when the Inbox is empty so the line still opens the Lists screen.
 * Hidden while the home Notes setting is off. The store is read off the main thread.
 */
internal fun HomeFragment.populateNoteLine() {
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
        val more = Notes.moreText((lines.inboxOpenCount - 1).coerceAtLeast(0), getString(R.string.note_home_more))
        binding.noteMore.text = more
        binding.noteMore.isVisible = item != null && more != null
        binding.noteRow.isVisible = true
    }
}

/** Tap on the note line: tick the shown Inbox item with Undo, or open Lists when there is none. */
internal fun HomeFragment.markTopNoteDone() {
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
        populateNoteLine()
        UndoMessage.show(activity, getString(R.string.lists_undo_item_done)) {
            AppScope.scope.launch {
                applyListsUpdate(store, appContext, TAG) { s ->
                    Lists.undoDoneOnce(s, item.id, System.currentTimeMillis())
                }
                withContext(Dispatchers.Main) { populateNoteLine() }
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

/** Long-press on the note line: all open notes, each with Done and Delete. */
internal fun HomeFragment.showNotesDialog() {
    val ctx = context ?: return
    val notes = Notes.pinnedFirst(notesStore().open())
    if (notes.isEmpty()) return
    val dialog = ctx.createDialog(R.string.notes_title, action = 0) { parent ->
        val context = parent.context
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        notes.forEach { column.addView(noteRow(it)) }
        ScrollView(context).apply {
            addView(column)
            layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }
    notesDialog?.dismiss()
    notesDialog = dialog
    dialog.setOnDismissListener { if (notesDialog === dialog) notesDialog = null }
    dialog.showRespectingStatusBar()
}

private fun HomeFragment.noteRow(note: Note): View {
    val context = requireContext()
    val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    row.addView(
        actionText(listOfNotNull(Notes.displayText(note), Notes.dateLabel(note)).joinToString(" · ")).apply {
            maxLines = 2
            if (note.pinned) {
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_pin, 0, 0, 0)
                compoundDrawablePadding = (8 * resources.displayMetrics.density).toInt()
            }
        },
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    )
    row.addView(actionText(getString(R.string.done)).apply {
        setOnClickListener {
            Haptics.perform(it, Haptics.Kind.MENU)
            notesStore().markDone(note.id)
            afterNoteChange()
        }
    })
    row.addView(actionText(getString(R.string.note_delete)).apply {
        setOnClickListener {
            Haptics.perform(it, Haptics.Kind.MENU)
            notesStore().delete(note.id)
            afterNoteChange()
        }
    })
    return row
}

private fun HomeFragment.actionText(label: String): TextView {
    val context = requireContext()
    return TextView(context).apply {
        TextViewCompat.setTextAppearance(this, R.style.TextSmall)
        val ripple = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
        setBackgroundResource(ripple.resourceId)
        minHeight = (48 * resources.displayMetrics.density).toInt()
        val pad = (8 * resources.displayMetrics.density).toInt()
        setPadding(pad, 0, pad, 0)
        gravity = Gravity.CENTER_VERTICAL
        text = label
    }
}

/** Refreshes the home line and the open dialog after a change made in the list. */
private fun HomeFragment.afterNoteChange() {
    populateNoteLine()
    notesDialog?.dismiss()
    showNotesDialog()
}
