package app.olauncher.ui.lists

import android.animation.ObjectAnimator
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.olauncher.R
import app.olauncher.data.Prefs
import app.olauncher.data.store.VikunjaCredentialStore
import app.olauncher.databinding.FragmentListsBinding
import app.olauncher.helper.AppScope
import app.olauncher.helper.Haptics
import app.olauncher.helper.SystemMotion
import app.olauncher.helper.UndoMessage
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.showAppActionPopup
import app.olauncher.helper.showPopupMenu
import app.olauncher.helper.showToast
import app.olauncher.lists.Lists
import app.olauncher.lists.ListsState
import app.olauncher.lists.ListsStatus
import app.olauncher.lists.ListsStore
import app.olauncher.lists.ListsSync
import app.olauncher.lists.TodoItem
import app.olauncher.lists.TodoList
import app.olauncher.ui.AppAction
import app.olauncher.ui.BaseFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Lists overview: a quiet page of cards, one per list, newest mutations
 * always written through [ListsStore] off the main thread. The optional
 * [ARG_LIST_ID] opens that list's detail straight away (the `:l` command).
 */
class ListsFragment : BaseFragment(), OverviewHost {

    private var _binding: FragmentListsBinding? = null
    private val binding get() = _binding!!

    private lateinit var prefs: Prefs
    private lateinit var store: ListsStore
    private lateinit var adapter: ListsAdapter
    private lateinit var appContext: Context
    private var state: ListsState = ListsState()
    private var animateCards = true
    private var workSyncing = false
    private var statusAnimator: ObjectAnimator? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentListsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefs = Prefs(requireContext())
        appContext = requireContext().applicationContext
        store = ListsStore(requireContext())
        animateCards = true
        adapter = ListsAdapter(this)
        binding.rvLists.layoutManager = LinearLayoutManager(requireContext())
        binding.rvLists.adapter = adapter
        binding.rvLists.itemAnimator = null
        binding.btnNewList.setOnClickListener { showNewListDialog() }
        // The activity is edge-to-edge: keep the New list button above the
        // navigation bar by adding its inset to the button's own margin.
        binding.root.setOnApplyWindowInsetsListener { _, insets ->
            val nav = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
            val base = (48 * resources.displayMetrics.density).toInt()
            binding.btnNewList.updateLayoutParams<ViewGroup.MarginLayoutParams> { bottomMargin = base + nav }
            insets
        }
        binding.root.requestApplyInsets()
        // A sync can change lists.json while this screen is open: re-read
        // whenever the unique work changes state (it also feeds the
        // "Syncing…" line), so a finished run's changes show up at once.
        WorkManager.getInstance(requireContext())
            .getWorkInfosForUniqueWorkLiveData(ListsSync.WORK_NAME)
            .observe(viewLifecycleOwner) { infos ->
                workSyncing = infos.any { it.state == WorkInfo.State.RUNNING }
                reload()
            }
    }

    override fun onResume() {
        super.onResume()
        refreshHook = { reload() }
        reload()
    }

    /** Reads the store off the main thread, seeds it once, then draws. */
    private fun reload() {
        viewLifecycleOwner.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { store.update { Lists.seedIfEmpty(it) } }
            if (_binding == null) return@launch
            state = loaded
            render()
            consumeListArg()
        }
    }

    /** Opens the list the fragment was started with, once it exists. */
    private fun consumeListArg() {
        val id = arguments?.getString(ARG_LIST_ID) ?: return
        arguments?.remove(ARG_LIST_ID)
        if (state.lists.none { it.id == id && !it.deleted }) return
        openList(id)
    }

    private fun render() {
        val context = _binding?.root?.context ?: return
        val hasServer = prefs.vikunjaBaseUrl.isNotBlank()
        val signedIn = !prefs.vikunjaLapsed
        val line = ListsStatus.line(
            hasServer = hasServer,
            signedIn = signedIn,
            syncing = workSyncing,
            pending = Lists.pendingChanges(state),
            error = state.failed.isNotEmpty(),
            lastSync = state.lastSyncOk ?: prefs.listsLastSync.takeIf { it > 0L },
            now = System.currentTimeMillis(),
            format = statusFormat(context),
        )
        val rows = ArrayList<OverviewItem>()
        // The overflow always shows: it carries the sync menu now, not just the
        // old-notes link.
        rows.add(OverviewItem.Header(line.kind, line.text, dotColor(context, line.kind), true))
        for (list in orderedLists()) {
            rows.add(OverviewItem.Card(list, Lists.openCount(state, list.id), animate = animateCards))
        }
        adapter.submitList(rows)
        animateCards = false
        renderSyncingDot(line.kind)
    }

    private fun orderedLists(): List<TodoList> {
        val inbox = Lists.inbox(state)
        val rest = state.lists.filter { !it.deleted && it.id != inbox?.id }.sortedBy { it.position }
        return listOfNotNull(inbox) + rest
    }

    private fun dotColor(context: Context, kind: ListsStatus.Kind): Int = when (kind) {
        ListsStatus.Kind.SYNCED -> ContextCompat.getColor(context, R.color.accentSage)
        ListsStatus.Kind.PENDING -> ContextCompat.getColor(context, R.color.accentSand)
        ListsStatus.Kind.ERROR, ListsStatus.Kind.SIGN_IN -> context.getColorFromAttr(R.attr.dangerColor)
        ListsStatus.Kind.SYNCING, ListsStatus.Kind.LOCAL_ONLY -> context.getColorFromAttr(R.attr.inkMuted)
    }

    private fun statusFormat(context: Context): ListsStatus.Format = ListsStatus.Format(
        synced = { context.getString(R.string.lists_sync_synced, it) },
        justNow = context.getString(R.string.lists_sync_just_now),
        minutesAgo = { context.getString(R.string.lists_sync_minutes_ago, it) },
        todayAt = { context.getString(R.string.lists_sync_today_at, it) },
        syncing = context.getString(R.string.lists_sync_syncing),
        pending = { count -> context.resources.getQuantityString(R.plurals.lists_sync_pending, count, count) },
        local = context.getString(R.string.lists_sync_local),
        signIn = context.getString(R.string.lists_sync_sign_in),
        error = context.getString(R.string.lists_sync_error),
    )

    /** Pulses the sync dot only while a sync runs; a static dot otherwise. */
    private fun renderSyncingDot(kind: ListsStatus.Kind) {
        statusAnimator?.cancel()
        statusAnimator = null
        binding.rvLists.post {
            val context = _binding?.root?.context ?: return@post
            val view = binding.rvLists.findViewHolderForAdapterPosition(0)?.itemView
                ?.findViewById<View>(R.id.ivSyncDot) ?: return@post
            view.alpha = 1f
            if (kind != ListsStatus.Kind.SYNCING || !SystemMotion.isAnimationsEnabled(context)) return@post
            statusAnimator = ObjectAnimator.ofFloat(view, View.ALPHA, 1f, 0.3f).apply {
                duration = SYNC_PULSE_MS
                repeatMode = ObjectAnimator.REVERSE
                repeatCount = ObjectAnimator.INFINITE
                start()
            }
        }
    }

    override fun onStatusClick(kind: ListsStatus.Kind) {
        when (kind) {
            // "Sign in again to sync" opens the sign-in dialog.
            ListsStatus.Kind.SIGN_IN -> showConnectDialog()
            // "Couldn't sync · tap to retry" retries.
            ListsStatus.Kind.ERROR -> ListsSync.requestSoon(requireContext())
            else -> Unit
        }
    }

    override fun onOverflowClick(anchor: View) {
        val context = requireContext()
        // The username needs the decrypted credential; the file check alone
        // cannot say who is signed in.
        val credential = VikunjaCredentialStore(context).read()
        val host = prefs.vikunjaBaseUrl.takeIf { it.isNotBlank() }?.let { Uri.parse(it).host }.orEmpty()
        anchor.showPopupMenu(R.menu.lists_overview, configure = { menu ->
            menu.findItem(R.id.menu_connected_as).apply {
                isVisible = credential != null
                isEnabled = false
                title = context.getString(R.string.lists_connected_as, credential?.username.orEmpty(), host)
            }
            menu.findItem(R.id.menu_sync_now).isVisible = credential != null && !prefs.vikunjaLapsed
            menu.findItem(R.id.menu_connect_sync).isVisible = credential == null || prefs.vikunjaLapsed
            menu.findItem(R.id.menu_sign_out).isVisible = credential != null
        }) { item ->
            when (item.itemId) {
                R.id.menu_old_notes -> findNavController().navigate(R.id.action_listsFragment_to_notesFragment)
                R.id.menu_sync_now -> ListsSync.requestSoon(context)
                R.id.menu_connect_sync -> showConnectDialog()
                R.id.menu_sign_out -> signOut()
            }
        }
    }

    /** The sign-in dialog; a finished sign-in re-reads the state it reset. */
    private fun showConnectDialog() {
        showListsConnectDialog(requireContext(), prefs, viewLifecycleOwner.lifecycleScope) { reload() }
    }

    /**
     * Signs out: the credential and the base URL are forgotten and the sync
     * work stops. The lists themselves stay exactly as they are — nothing
     * local is deleted or reset.
     */
    private fun signOut() {
        val context = requireContext()
        Haptics.perform(binding.root, Haptics.Kind.MENU)
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                VikunjaCredentialStore(context).clear()
                prefs.vikunjaBaseUrl = ""
                prefs.vikunjaLapsed = false
                ListsSync.stop(context)
            }
            context.showToast(getString(R.string.lists_signed_out_toast))
            reload()
        }
    }

    override fun onCardClick(list: TodoList) {
        Haptics.tick(binding.root)
        openList(list.id)
    }

    override fun onCardLongClick(list: TodoList, anchor: View) {
        if (list.isInbox) return
        Haptics.perform(anchor, Haptics.Kind.LONG_PRESS)
        anchor.showAppActionPopup(
            list.title,
            listOf(
                AppAction(AppAction.Id.RENAME, R.string.lists_rename),
                AppAction(AppAction.Id.LIST_DELETE, R.string.lists_delete, isDestructive = true),
            ),
        ) { action ->
            when (action.id) {
                AppAction.Id.RENAME -> showListNameDialog(requireContext(), layoutInflater, R.string.lists_rename, list.title) { name ->
                    mutate { Lists.renameList(it, list.id, name) }
                }
                AppAction.Id.LIST_DELETE -> deleteList(list)
                else -> Unit
            }
        }
    }

    private fun openList(listId: String, focus: Boolean = false) {
        findNavController().navigate(
            R.id.action_listsFragment_to_listDetailFragment,
            bundleOf(ARG_LIST_ID to listId, ListDetailFragment.ARG_FOCUS to focus),
        )
    }

    private fun showNewListDialog() {
        showListNameDialog(requireContext(), layoutInflater, R.string.lists_new, "") { name ->
            viewLifecycleOwner.lifecycleScope.launch {
                var created: String? = null
                withContext(Dispatchers.IO) {
                    store.update { current ->
                        val result = Lists.addList(current, name)
                        created = result.list?.id
                        result.state
                    }
                    if (created != null) ListsSync.requestSoon(appContext)
                }
                val listId = created
                if (listId == null) {
                    Haptics.perform(_binding?.root, Haptics.Kind.REJECT)
                } else {
                    openList(listId, focus = true)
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
            reload()
            val restore = removed ?: return@launch
            val items = removedItems
            UndoMessage.show(activity, getString(R.string.lists_undo_list_deleted)) {
                AppScope.scope.launch {
                    store.update { current -> Lists.restoreList(current, restore, items, System.currentTimeMillis()) }
                    withContext(Dispatchers.Main) {
                        if (_binding != null) reload()
                    }
                }
            }
        }
    }

    /** Applies [block] through the store on a background thread, then redraws. */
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
        statusAnimator?.cancel()
        statusAnimator = null
        refreshHook = null
        super.onDestroyView()
        _binding = null
    }

    companion object {
        /** Navigation argument: a list to open straight away, or absent for the overview. */
        const val ARG_LIST_ID = "listId"
        private const val SYNC_PULSE_MS = 600L

        /** Redraws the overview after a change made on the detail screen (e.g. its Undo). */
        internal var refreshHook: (() -> Unit)? = null
    }
}
