package app.olauncher.ui.lists

import android.content.Context
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.work.WorkManager
import app.olauncher.R
import app.olauncher.databinding.FragmentListDetailBinding
import app.olauncher.helper.AppScope
import app.olauncher.helper.Haptics
import app.olauncher.helper.MotionPolicy
import app.olauncher.helper.SystemMotion
import app.olauncher.helper.UndoMessage
import app.olauncher.helper.showKeyboard
import app.olauncher.helper.showPopupMenu
import app.olauncher.helper.showToast
import app.olauncher.lists.ListRows
import app.olauncher.lists.Lists
import app.olauncher.lists.ListsState
import app.olauncher.lists.ListsStore
import app.olauncher.lists.ListsSync
import app.olauncher.lists.TodoItem
import app.olauncher.lists.TodoList
import app.olauncher.ui.BaseFragment
import app.olauncher.ui.today.ImeInset
import app.olauncher.ui.today.TodayChips
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One list: its header, open items, Done section and the quick-add composer. */
class ListDetailFragment : BaseFragment(), DetailHost {

    private var _binding: FragmentListDetailBinding? = null
    private val binding get() = _binding!!

    private lateinit var store: ListsStore
    private lateinit var adapter: ListDetailAdapter
    private lateinit var appContext: Context
    private var state: ListsState = ListsState()
    private var listId: String? = null
    private var focusRequested = false
    private var focusedComposer = false

    /** How many done items the expanded section currently shows. */
    private var doneLimit = ListRows.DONE_PAGE_SIZE

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentListDetailBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val id = arguments?.getString(ListsFragment.ARG_LIST_ID)
        if (id == null) {
            findNavController().popBackStack()
            return
        }
        listId = id
        focusRequested = arguments?.getBoolean(ARG_FOCUS) == true
        appContext = requireContext().applicationContext
        store = ListsStore(requireContext())
        adapter = ListDetailAdapter(this)
        binding.rvItems.layoutManager = LinearLayoutManager(requireContext())
        binding.rvItems.adapter = adapter
        binding.rvItems.addItemDecoration(ListDividerDecoration(requireContext(), adapter))
        val animators = SystemMotion.isAnimationsEnabled(requireContext())
        binding.rvItems.itemAnimator = if (animators) {
            DefaultItemAnimator().apply {
                addDuration = MotionPolicy.TODAY_DURATION_MS
                removeDuration = MotionPolicy.TODAY_DURATION_MS
                moveDuration = MotionPolicy.TODAY_DURATION_MS
                supportsChangeAnimations = false
            }
        } else {
            null
        }
        binding.etQuickAdd.setText(drafts[id] ?: "")
        binding.etQuickAdd.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                setQuickAddEnabled(!s.isNullOrBlank())
                renderSuggestions()
            }
        })
        setQuickAddEnabled(!binding.etQuickAdd.text.isNullOrBlank())
        binding.btnQuickAdd.setOnClickListener { addFromComposer() }
        binding.etQuickAdd.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
            addFromComposer()
            true
        }
        binding.btnBack.setOnClickListener { onBackClick() }
        // The row height includes the live top inset; moving the list viewport
        // (not just its content) below the bar keeps rows from drawing behind
        // it or the status bar, including after an inset change.
        binding.backBar.addOnLayoutChangeListener { bar, _, _, _, _, _, _, _, _ ->
            val b = _binding ?: return@addOnLayoutChangeListener
            b.rvItems.updateLayoutParams<FrameLayout.LayoutParams> { topMargin = bar.height }
        }
        // Same at the bottom: the composer's height includes the live keyboard
        // or navigation-bar inset and grows with multi-line input, so ending
        // the viewport at its top edge keeps rows from showing through it.
        binding.composer.addOnLayoutChangeListener { composer, _, _, _, _, _, _, _, _ ->
            val b = _binding ?: return@addOnLayoutChangeListener
            b.rvItems.updateLayoutParams<FrameLayout.LayoutParams> { bottomMargin = composer.height }
        }
        binding.root.setOnApplyWindowInsetsListener { _, insets ->
            val imeVisible = insets.isVisible(WindowInsets.Type.ime())
            val imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom
            val navBottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
            val density = resources.displayMetrics.density
            binding.composer.updatePadding(
                bottom = ImeInset.pinnedBottomPadding(imeVisible, imeBottom, navBottom + (16 * density).toInt()),
            )
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            val cutout = insets.getInsets(WindowInsets.Type.displayCutout())
            val horizontal = DetailTopInset.horizontal(
                // Matches the 12dp base in fragment_list_detail.xml.
                basePaddingPx = (12 * density).toInt(),
                barsLeftPx = bars.left,
                cutoutLeftPx = cutout.left,
                barsRightPx = bars.right,
                cutoutRightPx = cutout.right,
            )
            // Prefs.showStatusBar may hide the bar (zero inset); a cutout can
            // still occupy the top edge in landscape, so take the larger one.
            binding.backBar.updatePadding(
                left = horizontal.left,
                top = DetailTopInset.top(
                    insets.getInsets(WindowInsets.Type.statusBars()).top,
                    cutout.top,
                ),
                right = horizontal.right,
            )
            insets
        }
        binding.root.requestApplyInsets()
        // A sync can change lists.json while this list is open: re-read
        // whenever the unique sync work reaches a finished state.
        WorkManager.getInstance(requireContext())
            .getWorkInfosForUniqueWorkLiveData(ListsSync.WORK_NAME)
            .observe(viewLifecycleOwner) { infos ->
                if (infos.any { it.state.isFinished }) reload()
            }
    }

    private fun setQuickAddEnabled(enabled: Boolean) {
        val b = _binding ?: return
        b.btnQuickAdd.isEnabled = enabled
        b.btnQuickAdd.alpha = if (enabled) 1f else QUICK_ADD_DISABLED_ALPHA
    }

    override fun onResume() {
        super.onResume()
        if (listId == null) return
        reload()
    }

    override fun onPause() {
        super.onPause()
        listId?.let { drafts[it] = _binding?.etQuickAdd?.text?.toString().orEmpty() }
    }

    private fun reload(scrollToLastOpen: Boolean = false) {
        viewLifecycleOwner.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { store.update { Lists.seedIfEmpty(it) } }
            if (_binding == null) return@launch
            state = loaded
            render(scrollToLastOpen)
        }
    }

    private fun render(scrollToLastOpen: Boolean = false) {
        val listId = listId ?: return
        val list = state.lists.firstOrNull { it.id == listId && !it.deleted }
        if (list == null) {
            findNavController().popBackStack()
            return
        }
        val today = LocalDate.now().toEpochDay()
        val rows = ListRows.build(
            state,
            listId,
            today,
            expanded.contains(listId),
            doneLimit,
            effectiveLabel(listId),
        )
        adapter.submitList(rows) {
            val b = _binding ?: return@submitList
            if (scrollToLastOpen) {
                val index = rows.indexOfLast { it is ListRows.Row.Item && !it.item.done }
                if (index >= 0) b.rvItems.smoothScrollToPosition(index)
            }
            maybeFocusComposer(rows)
        }
        renderSuggestions()
    }

    /** The remembered label that still exists, or null for All. */
    private fun effectiveLabel(listId: String): String? {
        val selected = ListRows.selectedLabel(ListRows.labelChips(state, listId), selectedLabels[listId])
        selectedLabels[listId] = selected
        return selected
    }

    private fun maybeFocusComposer(rows: List<ListRows.Row>) {
        if (!focusRequested || focusedComposer) return
        if (rows.any { it is ListRows.Row.Item }) return
        focusedComposer = true
        binding.etQuickAdd.post { binding.etQuickAdd.showKeyboard() }
    }

    private fun addFromComposer() {
        val listId = listId ?: return
        val titles = binding.etQuickAdd.text?.toString().orEmpty()
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (titles.isEmpty()) return
        // A new item must never seem to vanish behind a label filter.
        selectedLabels[listId] = null
        doneLimit = ListRows.DONE_PAGE_SIZE
        Haptics.tick(binding.etQuickAdd)
        binding.etQuickAdd.setText("")
        binding.etQuickAdd.requestFocus()
        val listTitle = state.lists.firstOrNull { it.id == listId }?.title.orEmpty()
        viewLifecycleOwner.lifecycleScope.launch {
            var existing: List<String> = emptyList()
            withContext(Dispatchers.IO) {
                store.update { current ->
                    val result = Lists.addMany(current, listId, titles, System.currentTimeMillis())
                    existing = result.existing
                    result.state
                }
                ListsSync.requestSoon(appContext)
            }
            reload(scrollToLastOpen = true)
            if (existing.isNotEmpty()) {
                // Done matches stay done: the composer's autocomplete is the
                // explicit way to reopen one.
                activity?.showToast(getString(R.string.lists_already_in, listTitle, existing.joinToString(", ")))
            }
        }
    }

    override fun onBackClick() {
        findNavController().popBackStack()
    }

    override fun onOverflowClick(anchor: View) {
        val list = state.lists.firstOrNull { it.id == listId } ?: return
        anchor.showPopupMenu(
            R.menu.list_detail,
            configure = { menu ->
                // Clearing deletes items, which a reusable checklist must never offer.
                menu.findItem(R.id.menu_clear_done).isVisible =
                    !Lists.isChecklist(state, list.id) && effectiveLabel(list.id) == null &&
                        Lists.visibleItems(state, list.id).any { it.done }
                menu.findItem(R.id.menu_delete_list).isVisible = !list.isInbox
            },
        ) { item ->
            when (item.itemId) {
                R.id.menu_rename_list -> showListNameDialog(requireContext(), layoutInflater, R.string.lists_rename, list.title) { name ->
                    mutate { Lists.renameList(it, list.id, name) }
                }
                R.id.menu_clear_done -> clearDone(list.id, anchor)
                R.id.menu_delete_list -> deleteList(list)
            }
        }
    }

    override fun onItemClick(item: TodoItem) {
        Haptics.tick(binding.root)
        ListItemSheet.show(
            requireContext(),
            item,
            state.lists.filter { !it.deleted },
            viewLifecycleOwner.lifecycleScope,
        ) { if (_binding != null) reload() }
    }

    /**
     * The checkbox: done reopens, picked returns to To Do, open is picked.
     * Every step is reversible at once, so no settle window is needed.
     */
    override fun onCheckClick(item: TodoItem) {
        Haptics.tick(binding.root)
        when {
            item.done -> mutate { Lists.toggleDone(it, item.id, System.currentTimeMillis()) }
            item.picked -> mutate { Lists.unpickItem(it, item.id, System.currentTimeMillis()) }
            else -> mutate { Lists.pickItem(it, item.id, System.currentTimeMillis()) }
        }
    }

    override fun onDoneToggle() {
        val listId = listId ?: return
        Haptics.tick(binding.root)
        if (!expanded.add(listId)) {
            expanded.remove(listId)
            doneLimit = ListRows.DONE_PAGE_SIZE
        }
        render()
    }

    override fun onShowMore() {
        Haptics.tick(binding.root)
        doneLimit += ListRows.DONE_PAGE_SIZE
        render()
    }

    override fun onFilterClick(label: String?) {
        Haptics.tick(binding.root)
        selectedLabels[listId ?: return] = label
        doneLimit = ListRows.DONE_PAGE_SIZE
        render()
    }

    override fun onClearDone(anchor: View) {
        val listId = listId ?: return
        if (Lists.isChecklist(state, listId)) return
        clearDone(listId, anchor)
    }

    /** Reopens every ticked or picked item in place; the snapshot makes Undo exact. */
    override fun onStartOver() {
        val listId = listId ?: return
        if (!Lists.isChecklist(state, listId)) return
        Haptics.confirm(binding.root)
        var unticked: List<TodoItem> = emptyList()
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                store.update { current ->
                    val result = Lists.startOver(current, listId, System.currentTimeMillis())
                    unticked = result.unticked
                    result.state
                }
                ListsSync.requestSoon(appContext)
            }
            reload()
            val snapshot = unticked
            if (snapshot.isEmpty()) return@launch
            UndoMessage.show(activity, getString(R.string.lists_undo_start_over)) {
                AppScope.scope.launch {
                    withContext(Dispatchers.IO) {
                        store.update { current ->
                            Lists.undoStartOver(current, snapshot, System.currentTimeMillis())
                        }
                        ListsSync.requestSoon(appContext)
                    }
                    withContext(Dispatchers.Main) { if (_binding != null) reload() }
                }
            }
        }
    }

    /** Completes every picked item at once; Undo restores the exact snapshots. */
    override fun onCheckout() {
        val listId = listId ?: return
        Haptics.confirm(binding.root)
        viewLifecycleOwner.lifecycleScope.launch {
            var checkedOut: List<TodoItem> = emptyList()
            withContext(Dispatchers.IO) {
                store.update { current ->
                    val result = Lists.checkout(current, listId, System.currentTimeMillis())
                    checkedOut = result.items
                    result.state
                }
                ListsSync.requestSoon(appContext)
            }
            reload()
            val snapshot = checkedOut
            if (snapshot.isEmpty()) return@launch
            UndoMessage.show(activity, getString(R.string.lists_undo_checkout)) {
                AppScope.scope.launch {
                    withContext(Dispatchers.IO) {
                        store.update { current ->
                            var updated = current
                            val now = System.currentTimeMillis()
                            for (item in snapshot) updated = Lists.restoreItem(updated, item, now)
                            updated
                        }
                        ListsSync.requestSoon(appContext)
                    }
                    withContext(Dispatchers.Main) { if (_binding != null) reload() }
                }
            }
        }
    }

    /** Reopens one done item (a composer suggestion) and offers Undo. */
    private fun reopenItem(item: TodoItem) {
        viewLifecycleOwner.lifecycleScope.launch {
            var before: TodoItem? = null
            withContext(Dispatchers.IO) {
                store.update { current ->
                    // Only a still-done item is reopened; a stale suggestion
                    // chip must not offer an Undo that reverts a later edit.
                    before = current.items.firstOrNull { it.id == item.id && it.done }
                    Lists.undoDoneOnce(current, item.id, System.currentTimeMillis())
                }
                ListsSync.requestSoon(appContext)
            }
            _binding?.etQuickAdd?.setText("")
            reload()
            val restore = before ?: return@launch
            UndoMessage.show(activity, getString(R.string.lists_undo_reopened)) {
                AppScope.scope.launch {
                    withContext(Dispatchers.IO) {
                        store.update { current -> Lists.restoreItem(current, restore, System.currentTimeMillis()) }
                        ListsSync.requestSoon(appContext)
                    }
                    withContext(Dispatchers.Main) { if (_binding != null) reload() }
                }
            }
        }
    }

    /**
     * The composer's autocomplete: up to three matching titles of this list.
     * A done match is offered as "· Done" and reopens on tap; an open or
     * picked match only clears the composer, since the item already exists.
     */
    private fun renderSuggestions() {
        val b = _binding ?: return
        val listId = listId ?: return
        // The composer holds one item per line: the line being typed is the query.
        val query = b.etQuickAdd.text?.toString().orEmpty().lines().lastOrNull { it.isNotBlank() }.orEmpty()
        val suggestions = Lists.suggestions(state, listId, query)
        b.suggestionRow.removeAllViews()
        b.suggestionRow.visibility = if (suggestions.isEmpty()) View.GONE else View.VISIBLE
        val context = b.root.context
        val gap = resources.getDimensionPixelSize(R.dimen.list_text_gap)
        for (item in suggestions) {
            val text = if (item.done) {
                context.getString(R.string.lists_suggestion_done, item.title)
            } else {
                item.title
            }
            val chip = TodayChips.newSelectableChip(context, text)
            chip.maxLines = 1
            chip.setOnClickListener {
                if (item.done) reopenItem(item) else b.etQuickAdd.setText("")
            }
            b.suggestionRow.addView(
                chip,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = gap },
            )
        }
    }

    private fun clearDone(listId: String, anchor: View) {
        Haptics.perform(anchor, Haptics.Kind.REJECT)
        var cleared: List<TodoItem> = emptyList()
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                store.update { current ->
                    cleared = current.items.filter { it.listId == listId && it.done && !it.deleted }
                    Lists.clearDone(current, listId, System.currentTimeMillis())
                }
                ListsSync.requestSoon(appContext)
            }
            reload()
            val count = cleared.size
            UndoMessage.show(
                activity,
                resources.getQuantityString(R.plurals.lists_undo_cleared, count, count),
            ) {
                val restore = cleared
                AppScope.scope.launch {
                    store.update { current ->
                        var updated = current
                        val now = System.currentTimeMillis()
                        for (item in restore) updated = Lists.restoreItem(updated, item, now)
                        updated
                    }
                    withContext(Dispatchers.Main) {
                        if (_binding != null) reload()
                    }
                }
            }
        }
    }

    private fun deleteList(list: TodoList) {
        Haptics.perform(binding.root, Haptics.Kind.REJECT)
        var removed: TodoList? = null
        var removedItems: List<TodoItem> = emptyList()
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                store.update { current ->
                    removed = current.lists.firstOrNull { it.id == list.id }
                    removedItems = current.items.filter { it.listId == list.id }
                    Lists.deleteList(current, list.id, System.currentTimeMillis())
                }
                ListsSync.requestSoon(appContext)
            }
            findNavController().popBackStack()
            val restore = removed ?: return@launch
            val items = removedItems
            UndoMessage.show(activity, getString(R.string.lists_undo_list_deleted)) {
                AppScope.scope.launch {
                    store.update { current -> Lists.restoreList(current, restore, items, System.currentTimeMillis()) }
                    withContext(Dispatchers.Main) { ListsFragment.refreshHook?.invoke() }
                }
            }
        }
    }

    private fun mutate(block: (ListsState) -> ListsState) {
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                store.update(block)
                ListsSync.requestSoon(appContext)
            }
            reload()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        doneLimit = ListRows.DONE_PAGE_SIZE
        _binding = null
    }

    companion object {
        /** Navigation argument: focus the composer when the list opens (a new list). */
        const val ARG_FOCUS = "focus"

        /** Quick-add button alpha while the composer is blank. */
        private const val QUICK_ADD_DISABLED_ALPHA = 0.4f

        /** Done-section expansion, remembered per list for the session. */
        private val expanded = HashSet<String>()

        /** Per-list composer draft, remembered for the session. */
        private val drafts = HashMap<String, String>()

        /** Per-list selected label, remembered for the session; null means All. */
        private val selectedLabels = HashMap<String, String?>()
    }
}
