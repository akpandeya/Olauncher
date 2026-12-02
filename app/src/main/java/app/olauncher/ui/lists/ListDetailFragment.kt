package app.olauncher.ui.lists

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import androidx.core.view.doOnLayout
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import app.olauncher.R
import app.olauncher.databinding.FragmentListDetailBinding
import app.olauncher.helper.Haptics
import app.olauncher.helper.MotionPolicy
import app.olauncher.helper.SystemMotion
import app.olauncher.helper.UndoMessage
import app.olauncher.helper.showKeyboard
import app.olauncher.helper.showPopupMenu
import app.olauncher.lists.ListRows
import app.olauncher.lists.Lists
import app.olauncher.lists.ListsState
import app.olauncher.lists.ListsStore
import app.olauncher.lists.ListsSync
import app.olauncher.lists.TodoItem
import app.olauncher.lists.TodoList
import app.olauncher.ui.BaseFragment
import app.olauncher.ui.today.ImeInset
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One list: its header, open items, Done section and the quick-add composer. */
class ListDetailFragment : BaseFragment(), DetailHost {

    private var _binding: FragmentListDetailBinding? = null
    private val binding get() = _binding!!

    private lateinit var store: ListsStore
    private lateinit var adapter: ListDetailAdapter
    private var state: ListsState = ListsState()
    private var listId: String? = null
    private var focusRequested = false
    private var focusedComposer = false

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
        binding.btnQuickAdd.setOnClickListener { addFromComposer() }
        binding.etQuickAdd.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
            addFromComposer()
            true
        }
        binding.root.setOnApplyWindowInsetsListener { _, insets ->
            val imeVisible = insets.isVisible(WindowInsets.Type.ime())
            val imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom
            val navBottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
            val density = resources.displayMetrics.density
            binding.composer.updatePadding(
                bottom = ImeInset.pinnedBottomPadding(imeVisible, imeBottom, navBottom + (16 * density).toInt()),
            )
            insets
        }
        binding.root.requestApplyInsets()
        binding.composer.doOnLayout {
            binding.rvItems.updatePadding(bottom = binding.composer.height + (24 * resources.displayMetrics.density).toInt())
        }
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
        val rows = ListRows.build(state, listId, today, expanded.contains(listId))
        adapter.listTitle = list.title
        adapter.listMeta = metaFor(list)
        adapter.submitList(rows) {
            if (scrollToLastOpen) {
                val index = rows.indexOfLast { it is ListRows.Row.Item && !it.item.done }
                if (index >= 0) binding.rvItems.smoothScrollToPosition(index)
            }
            maybeFocusComposer(rows)
        }
    }

    private fun metaFor(list: TodoList): String {
        val open = Lists.openCount(state, list.id)
        val openText = resources.getQuantityString(R.plurals.lists_open_count, open, open)
        return if (list.ownerName.isBlank()) openText
        else "$openText · " + getString(R.string.lists_from_owner, list.ownerName)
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
        Haptics.tick(binding.etQuickAdd)
        binding.etQuickAdd.setText("")
        binding.etQuickAdd.requestFocus()
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                store.update { Lists.addMany(it, listId, titles, System.currentTimeMillis()).state }
                ListsSync.requestSoon(requireContext())
            }
            reload(scrollToLastOpen = true)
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
                menu.findItem(R.id.menu_clear_done).isVisible = Lists.visibleItems(state, list.id).any { it.done }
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
        ) { reload() }
    }

    override fun onCheckClick(item: TodoItem) {
        if (item.done) Haptics.tick(binding.root) else Haptics.confirm(binding.root)
        mutate { Lists.toggleDone(it, item.id, System.currentTimeMillis()) }
    }

    override fun onDoneToggle() {
        val listId = listId ?: return
        Haptics.tick(binding.root)
        if (!expanded.add(listId)) expanded.remove(listId)
        render()
    }

    override fun onClearDone(anchor: View) {
        val listId = listId ?: return
        clearDone(listId, anchor)
    }

    private fun clearDone(listId: String, anchor: View) {
        val snapshot = state
        Haptics.perform(anchor, Haptics.Kind.REJECT)
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                store.update { Lists.clearDone(it, listId, System.currentTimeMillis()) }
                ListsSync.requestSoon(requireContext())
            }
            reload()
            val cleared = snapshot.items.count { it.listId == listId && it.done && !it.deleted }
            UndoMessage.show(
                activity,
                resources.getQuantityString(R.plurals.lists_undo_cleared, cleared, cleared),
            ) {
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) { store.update { snapshot } }
                    reload()
                }
            }
        }
    }

    private fun deleteList(list: TodoList) {
        val snapshot = state
        Haptics.perform(binding.root, Haptics.Kind.REJECT)
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                store.update { Lists.deleteList(it, list.id, System.currentTimeMillis()) }
                ListsSync.requestSoon(requireContext())
            }
            findNavController().popBackStack()
            UndoMessage.show(activity, getString(R.string.lists_undo_list_deleted)) {
                CoroutineScope(Dispatchers.IO).launch {
                    store.update { snapshot }
                    withContext(Dispatchers.Main) { ListsFragment.refreshHook?.invoke() }
                }
            }
        }
    }

    private fun mutate(block: (ListsState) -> ListsState) {
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                store.update(block)
                ListsSync.requestSoon(requireContext())
            }
            reload()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        /** Navigation argument: focus the composer when the list opens (a new list). */
        const val ARG_FOCUS = "focus"

        /** Done-section expansion, remembered per list for the session. */
        private val expanded = HashSet<String>()

        /** Per-list composer draft, remembered for the session. */
        private val drafts = HashMap<String, String>()
    }
}
