package app.olauncher.ui.lists

import android.app.Activity
import android.content.Context
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.Menu
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import androidx.appcompat.content.res.AppCompatResources
import app.olauncher.R
import app.olauncher.databinding.DialogListItemBinding
import app.olauncher.helper.AppScope
import app.olauncher.helper.Haptics
import app.olauncher.helper.Notes
import app.olauncher.helper.OlDialog
import app.olauncher.helper.UndoMessage
import app.olauncher.helper.createDialog
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.showPopupMenu
import app.olauncher.lists.Lists
import app.olauncher.lists.ListsStore
import app.olauncher.lists.ListsSync
import app.olauncher.lists.TodoItem
import app.olauncher.lists.TodoList
import app.olauncher.ui.notes.AddNoteSheet
import app.olauncher.ui.today.ImeInset
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The item edit sheet: title, note, due date with Clear, the list it belongs
 * to, Delete with undo and Save. Window and IME handling follow [AddNoteSheet]
 * so it behaves like the app's other bottom sheet.
 */
@android.annotation.SuppressLint("ResourceType") // text_colors_chip is a colour selector kept in drawable/
object ListItemSheet {

    fun show(
        context: Context,
        item: TodoItem,
        lists: List<TodoList>,
        scope: CoroutineScope,
        onChanged: () -> Unit,
    ) {
        val store = ListsStore(context)
        val dialog = OlDialog(context)
        val b = DialogListItemBinding.inflate(LayoutInflater.from(dialog.context))
        var dueDay = item.dueDay
        var listId = item.listId
        var listTitle = lists.firstOrNull { it.id == listId }?.title.orEmpty()
        var saved = false

        fun draftChanged(): Boolean {
            val title = b.etItemTitle.text?.toString().orEmpty()
            val note = b.etItemNote.text?.toString().orEmpty()
            return title.trim() != item.title || note != item.note || dueDay != item.dueDay || listId != item.listId
        }

        fun renderDue() {
            val due = dueDay
            b.tvDueValue.isSelected = false
            b.tvDueValue.setBackgroundResource(R.drawable.today_chip)
            b.tvDueValue.setTextColor(AppCompatResources.getColorStateList(context, R.drawable.text_colors_chip))
            if (due == null) {
                b.tvDueValue.setText(R.string.lists_item_no_date)
                return
            }
            val date = LocalDate.ofEpochDay(due)
            val today = LocalDate.now().toEpochDay()
            when {
                due < today -> {
                    b.tvDueValue.text = context.getString(R.string.lists_due_overdue, Notes.dateLabel(date).substringAfter(" "))
                    b.tvDueValue.setBackgroundResource(R.drawable.list_chip_overdue)
                    b.tvDueValue.setTextColor(context.getColorFromAttr(R.attr.dangerColor))
                }
                due == today -> {
                    b.tvDueValue.text = context.getString(R.string.lists_due_today)
                    b.tvDueValue.isSelected = true
                }
                due == today + 1 -> b.tvDueValue.text = context.getString(R.string.lists_due_tomorrow)
                else -> b.tvDueValue.text = Notes.dateLabel(date)
            }
        }

        fun renderList() {
            b.tvListValue.text = listTitle
        }

        fun cancel() {
            if (!draftChanged()) {
                dialog.dismiss()
                return
            }
            context.createDialog(
                title = R.string.lists_item_discard_title,
                action = R.string.lists_item_discard_action,
                message = R.string.lists_item_discard_message,
                onAction = { dialog.dismiss() },
            ).showRespectingStatusBar()
        }

        fun delete() {
            dialog.dismiss()
            Haptics.perform(b.root, Haptics.Kind.REJECT)
            val appContext = context.applicationContext
            scope.launch {
                var oldItem: TodoItem? = null
                withContext(Dispatchers.IO) {
                    store.update { state ->
                        oldItem = state.items.firstOrNull { it.id == item.id }
                        Lists.deleteItem(state, item.id, System.currentTimeMillis())
                    }
                    ListsSync.requestSoon(appContext)
                }
                onChanged()
                val restore = oldItem
                if (restore != null) {
                    UndoMessage.show(context as? Activity, context.getString(R.string.lists_undo_item_deleted)) {
                        AppScope.scope.launch {
                            store.update { state -> Lists.restoreItem(state, restore, System.currentTimeMillis()) }
                            withContext(Dispatchers.Main) { onChanged() }
                        }
                    }
                }
            }
        }

        b.etItemTitle.setText(item.title)
        b.etItemNote.setText(item.note)
        b.rowDue.setOnClickListener {
            AddNoteSheet.pickDate(context, dueDay?.let { LocalDate.ofEpochDay(it) }) { picked ->
                dueDay = picked?.toEpochDay()
                renderDue()
            }
        }
        b.rowList.setOnClickListener {
            b.rowList.showPopupMenu(configure = { menu ->
                lists.forEachIndexed { index, list ->
                    menu.add(Menu.NONE, index, index, list.title).apply {
                        isCheckable = true
                        isChecked = list.id == listId
                    }
                }
            }) { menuItem ->
                val picked = lists.getOrNull(menuItem.itemId) ?: return@showPopupMenu
                listId = picked.id
                listTitle = picked.title
                renderList()
            }
        }
        b.btnItemCancel.setOnClickListener { cancel() }
        b.btnItemDelete.setOnClickListener { delete() }
        b.btnItemSave.setOnClickListener {
            val title = b.etItemTitle.text?.toString().orEmpty().trim()
            if (title.isEmpty()) {
                Haptics.perform(b.etItemTitle, Haptics.Kind.REJECT)
                return@setOnClickListener
            }
            val note = b.etItemNote.text?.toString().orEmpty()
            val moved = listId != item.listId
            val movedTitle = listTitle
            Haptics.tick(b.btnItemSave)
            saved = true
            dialog.dismiss()
            val appContext = context.applicationContext
            scope.launch {
                var oldItem: TodoItem? = null
                withContext(Dispatchers.IO) {
                    store.update { state ->
                        oldItem = state.items.firstOrNull { it.id == item.id }
                        var updated = Lists.edit(state, item.id, title, note, dueDay, System.currentTimeMillis())
                        if (moved) updated = Lists.moveItem(updated, item.id, listId, System.currentTimeMillis())
                        updated
                    }
                    ListsSync.requestSoon(appContext)
                }
                onChanged()
                val restore = oldItem
                if (moved && restore != null) {
                    UndoMessage.show(context as? Activity, context.getString(R.string.lists_undo_moved, movedTitle)) {
                        AppScope.scope.launch {
                            store.update { state -> Lists.restoreItem(state, restore, System.currentTimeMillis()) }
                            withContext(Dispatchers.Main) { onChanged() }
                        }
                    }
                }
            }
        }
        renderDue()
        renderList()

        dialog.setView(b.root)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                if (!saved) cancel()
                true
            } else keyCode == KeyEvent.KEYCODE_BACK
        }
        // Same edge-to-edge window/IME handling as AddNoteSheet: the decor view
        // reads the raw insets and the bottom-anchored window rides the keyboard.
        var imeShown = false
        dialog.window?.apply {
            setGravity(Gravity.BOTTOM)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            decorView.setOnApplyWindowInsetsListener { decor, insets ->
                val imeVisible = insets.isVisible(WindowInsets.Type.ime())
                if (imeVisible != imeShown) {
                    imeShown = imeVisible
                    val density = context.resources.displayMetrics.density
                    val ride = ImeInset.ride(
                        imeVisible = imeVisible,
                        imeBottomPx = insets.getInsets(WindowInsets.Type.ime()).bottom,
                        navBottomPx = insets.getInsets(WindowInsets.Type.navigationBars()).bottom,
                        statusTopPx = insets.getInsets(WindowInsets.Type.statusBars()).top,
                        screenHeightPx = context.resources.displayMetrics.heightPixels,
                        density = density,
                    )
                    b.scrollItem.maxHeightPx = ride.scrollCap
                    val params = attributes
                    if (params.y != ride.lift) {
                        params.y = ride.lift
                        attributes = params
                    }
                }
                decor.onApplyWindowInsets(insets)
            }
        }
        dialog.showRespectingStatusBar()
    }
}
