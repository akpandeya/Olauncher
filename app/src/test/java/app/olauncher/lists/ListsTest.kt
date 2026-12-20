package app.olauncher.lists

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListsTest {

    private val inbox = TodoList(
        id = "l-inbox-1",
        serverId = 41L,
        title = "Inbox",
        position = 0,
        isInbox = true,
    )
    private val shopping = TodoList(
        id = "l-shopping-1",
        serverId = 42L,
        title = "Shopping",
        position = 1,
        hexColor = "#7fe1c4",
    )
    private val localList = TodoList(id = "l-local-1", title = "Errands", position = 2)

    private fun syncedItem(
        id: String,
        listId: String,
        title: String,
        dirty: Set<ItemField> = emptySet(),
    ) = TodoItem(
        id = id,
        listId = listId,
        serverId = 700L + title.length,
        title = title,
        created = 1_000L,
        updated = 1_100L,
        dirtyFields = dirty,
        serverUpdated = "2026-01-02T03:04:05Z",
    )

    private fun localItem(id: String, listId: String, title: String) = TodoItem(
        id = id,
        listId = listId,
        title = title,
        created = 1_200L,
        updated = 1_250L,
    )

    private fun baseState(
        lists: List<TodoList> = listOf(inbox, shopping, localList),
        items: List<TodoItem> = emptyList(),
    ) = ListsState(
        version = 3,
        serverKey = "https://lists.example.org",
        lists = lists,
        items = items,
        lastSyncOk = 9_000L,
        failed = listOf("i-a", "i-b"),
    )

    // ---------------------------------------------------------------- codec

    @Test
    fun `codec round trips every field`() {
        val state = ListsState(
            version = 4,
            serverKey = "https://vk.example.org/",
            lists = listOf(
                TodoList(
                    id = "l-aaa",
                    serverId = 17L,
                    parentServerId = 5L,
                    title = "Work",
                    position = 5,
                    isInbox = false,
                    hexColor = "#a1b2c3",
                    ownerName = "partner",
                    deleted = true,
                    dirty = true,
                ),
                TodoList(id = "l-bbb", title = "Inbox", position = 0, isInbox = true),
            ),
            items = listOf(
                TodoItem(
                    id = "i-aaa",
                    listId = "l-aaa",
                    serverId = 91L,
                    title = "  spaced   title ",
                    note = "line one\nline two",
                    labels = listOf("Errand", "Town", "two words"),
                    done = true,
                    doneAt = 777L,
                    dueDay = 20_600L,
                    created = 111L,
                    updated = 222L,
                    dirtyFields = setOf(ItemField.NOTE, ItemField.DUE),
                    deleted = true,
                    createAttempted = true,
                    createAttemptedTitle = "Sent title",
                    serverUpdated = "w-3",
                ),
                TodoItem(id = "i-bbb", listId = "l-bbb", title = "open", created = 5L, updated = 6L),
            ),
            lastSyncOk = 654_321L,
            failed = listOf("i-x", "i-y"),
        )
        assertEquals(state, ListsCodec.decode(ListsCodec.encode(state)))
    }

    @Test
    fun `corrupt top-level json decodes to an empty state`() {
        assertEquals(ListsState(), ListsCodec.decode("{not json at all"))
        assertEquals(ListsState(), ListsCodec.decode("[\"an array not an object\"]"))
        assertEquals(ListsState(), ListsCodec.decode(""))
        assertEquals(ListsState(), ListsCodec.decode("   "))
    }

    @Test
    fun `a single bad entry is skipped and unknown fields ignored`() {
        val json = """
            {
              "version": 2,
              "serverKey": "k",
              "nonsense": {"x": 1},
              "lists": [
                {"id": "l-1", "title": "Good", "position": 0, "futureField": true},
                {"title": "no id"},
                {"id": "l-2", "title": "Also good", "position": 1}
              ],
              "items": [
                {"id": "i-1", "listId": "l-1", "title": "Good item", "created": 3, "updated": 4},
                {"listId": "l-1", "title": "no id item", "created": 3, "updated": 4},
                {"id": "i-2", "listId": "l-1", "title": "Second good", "created": 5, "updated": 6}
              ],
              "lastSyncOk": 42
            }
        """.trimIndent()
        val state = ListsCodec.decode(json)
        assertEquals(listOf("Good", "Also good"), state.lists.map { it.title })
        assertEquals(listOf("Good item", "Second good"), state.items.map { it.title })
        assertEquals(2, state.version)
        assertEquals("k", state.serverKey)
        assertEquals(42L, state.lastSyncOk)
    }

    @Test
    fun `an old file without createAttemptedTitle loads with an empty sent title`() {
        val json = """
            {"version": 1, "items": [
              {"id": "i-1", "listId": "l-1", "title": "t", "created": 3, "updated": 4, "createAttempted": true}
            ]}
        """.trimIndent()
        val item = ListsCodec.decode(json).items.single()
        assertEquals("", item.createAttemptedTitle)
        assertTrue(item.createAttempted)
    }

    @Test
    fun `null optionals stay null through the codec`() {
        val state = ListsState(
            lists = listOf(TodoList(id = "l-1", title = "No server", position = 0)),
            items = listOf(TodoItem(id = "i-1", listId = "l-1", title = "t", created = 1L, updated = 2L)),
        )
        assertEquals(state, ListsCodec.decode(ListsCodec.encode(state)))
    }

    @Test
    fun `an old file without parent and labels loads with the new defaults`() {
        val json = """
            {"version": 1, "lists": [
              {"id": "l-1", "title": "Old", "position": 0, "serverId": 9}
            ], "items": [
              {"id": "i-1", "listId": "l-1", "title": "t", "created": 3, "updated": 4, "serverId": 8}
            ]}
        """.trimIndent()
        val state = ListsCodec.decode(json)
        assertNull(state.lists.single().parentServerId)
        assertEquals(9L, state.lists.single().serverId)
        assertEquals(emptyList<String>(), state.items.single().labels)
    }

    @Test
    fun `parent and labels survive the codec round trip`() {
        val state = ListsState(
            lists = listOf(
                TodoList(id = "l-1", title = "Top", position = 0),
                TodoList(id = "l-2", serverId = 7L, parentServerId = 12L, title = "Child", position = 1),
            ),
            items = listOf(
                TodoItem(
                    id = "i-1", listId = "l-2", serverId = 3L, title = "t",
                    labels = listOf("a", "b", "c"), created = 1L, updated = 2L,
                ),
            ),
        )
        assertEquals(state, ListsCodec.decode(ListsCodec.encode(state)))
        // A state without labels writes no labels key at all.
        val plain = state.copy(items = listOf(state.items.single().copy(labels = emptyList())))
        assertFalse(ListsCodec.encode(plain).contains("labels"))
    }

    // ------------------------------------------------------------- listTree

    /** (title, children) pairs, nested, for compact tree assertions. */
    private fun tree(nodes: List<Lists.ListTree>): List<Any?> =
        nodes.map { it.list.title to tree(it.children) }

    private fun tree(state: ListsState): List<Any?> = tree(Lists.listTree(state))

    @Test
    fun `listTree nests children under their parents in display order`() {
        val state = ListsState(
            lists = listOf(
                TodoList(id = "l-inbox", serverId = 1L, title = "Inbox", position = 0, isInbox = true),
                TodoList(id = "l-zeta", serverId = 5L, parentServerId = 3L, title = "Zeta", position = 9),
                TodoList(id = "l-beta", serverId = 3L, title = "Beta", position = 4),
                TodoList(id = "l-alpha", serverId = 2L, title = "Alpha", position = 2),
                TodoList(id = "l-local", title = "Local", position = 6),
            ),
        )
        assertEquals(
            listOf(
                "Inbox" to emptyList<Any?>(),
                "Alpha" to emptyList<Any?>(),
                "Beta" to listOf("Zeta" to emptyList<Any?>()),
                "Local" to emptyList<Any?>(),
            ),
            tree(state),
        )
    }

    @Test
    fun `listTree nests any depth deep`() {
        val state = ListsState(
            lists = listOf(
                TodoList(id = "l-1", serverId = 1L, title = "Root", position = 0),
                TodoList(id = "l-2", serverId = 2L, parentServerId = 1L, title = "Mid", position = 1),
                TodoList(id = "l-3", serverId = 3L, parentServerId = 2L, title = "Leaf", position = 2),
                TodoList(id = "l-4", serverId = 4L, parentServerId = 3L, title = "Deep", position = 3),
            ),
        )
        assertEquals(
            listOf("Root" to listOf("Mid" to listOf("Leaf" to listOf("Deep" to emptyList<Any?>())))),
            tree(state),
        )
    }

    @Test
    fun `listTree promotes lists with an unknown or deleted parent to top level`() {
        val state = ListsState(
            lists = listOf(
                TodoList(id = "l-orphan", serverId = 9L, parentServerId = 404L, title = "Orphan", position = 1),
                TodoList(id = "l-parent", serverId = 7L, title = "Parent", position = 2),
                TodoList(id = "l-kid", serverId = 8L, parentServerId = 7L, title = "Kid", position = 3),
                TodoList(id = "l-gone", serverId = 5L, deleted = true, title = "Gone", position = 4),
                TodoList(id = "l-under-gone", serverId = 6L, parentServerId = 5L, title = "Under gone", position = 5),
            ),
        )
        val built = Lists.listTree(state)
        assertEquals(
            listOf("Orphan", "Parent", "Under gone"),
            built.map { it.list.title },
        )
        assertEquals(listOf("Kid"), built.first { it.list.title == "Parent" }.children.map { it.list.title })
    }

    @Test
    fun `listTree keeps every list of a parent cycle exactly once`() {
        fun flatten(nodes: List<Lists.ListTree>): List<String> =
            nodes.flatMap { listOf(it.list.title) + flatten(it.children) }

        // A↔B unrolls into the chain A → B, starting at the first list.
        val two = ListsState(
            lists = listOf(
                TodoList(id = "l-a", serverId = 1L, parentServerId = 2L, title = "A", position = 0),
                TodoList(id = "l-b", serverId = 2L, parentServerId = 1L, title = "B", position = 1),
            ),
        )
        val built = Lists.listTree(two)
        assertEquals(listOf("A"), built.map { it.list.title })
        assertEquals(listOf("B"), built.single().children.map { it.list.title })

        // A three-way cycle unrolls into One → Two → Three.
        val three = ListsState(
            lists = listOf(
                TodoList(id = "l-1", serverId = 1L, parentServerId = 3L, title = "One", position = 0),
                TodoList(id = "l-2", serverId = 2L, parentServerId = 1L, title = "Two", position = 1),
                TodoList(id = "l-3", serverId = 3L, parentServerId = 2L, title = "Three", position = 2),
            ),
        )
        assertEquals(listOf("One", "Two", "Three"), flatten(Lists.listTree(three)))
        assertEquals(
            listOf("One" to listOf("Two" to listOf("Three" to emptyList<Any?>()))),
            tree(three),
        )
    }

    @Test
    fun `listTree drops deleted lists and promotes their subtree to top level`() {
        val state = ListsState(
            lists = listOf(
                TodoList(id = "l-1", serverId = 1L, title = "Keep", position = 0),
                TodoList(id = "l-2", serverId = 2L, parentServerId = 1L, deleted = true, title = "Deleted child", position = 1),
                TodoList(id = "l-3", serverId = 3L, parentServerId = 2L, title = "Grandchild", position = 2),
            ),
        )
        assertEquals(
            listOf("Keep" to emptyList<Any?>(), "Grandchild" to emptyList<Any?>()),
            tree(state),
        )
    }

    @Test
    fun `listTree of an empty state is empty`() {
        assertTrue(Lists.listTree(ListsState()).isEmpty())
    }

    // ------------------------------------------------------------- addItem

    @Test
    fun `addItem cleans the title and caps it at 300 chars`() {
        val state = Lists.addItem(baseState(), localList.id, "  buy   coffee\n  now  ", 5_000L)
        val item = state.items.single()
        assertEquals("buy coffee now", item.title)
        assertEquals(localList.id, item.listId)
        assertEquals(5_000L, item.created)
        assertEquals(5_000L, item.updated)
        assertNull(item.serverId)
        assertTrue(item.id.startsWith("i-"))
        val long = Lists.addItem(baseState(), localList.id, "x".repeat(350), 5_000L)
        assertEquals(300, long.items.single().title.length)
    }

    @Test
    fun `two added items get different ids`() {
        var state = Lists.addItem(baseState(), localList.id, "one", 5_000L)
        state = Lists.addItem(state, localList.id, "two", 5_001L)
        assertNotEquals(state.items[0].id, state.items[1].id)
    }

    @Test
    fun `addItem refuses blank titles and unknown or deleted lists`() {
        val withDeleted = baseState(lists = baseState().lists + TodoList(id = "l-dead", title = "Dead", deleted = true))
        val state = baseState()
        assertEquals(state, Lists.addItem(state, localList.id, "   \n ", 1L))
        assertEquals(state, Lists.addItem(state, "l-missing", "nope", 1L))
        assertEquals(withDeleted, Lists.addItem(withDeleted, "l-dead", "nope", 1L))
    }

    @Test
    fun `addItem keeps a due day`() {
        val state = Lists.addItem(baseState(), localList.id, "rent", 5L, dueDay = 20_700L)
        assertEquals(20_700L, state.items.single().dueDay)
    }

    // ------------------------------------------------------------- addMany

    @Test
    fun `addMany skips blanks and existing titles in any state, reporting them`() {
        val state = baseState(
            items = listOf(
                syncedItem("i-milk", localList.id, "Milk"),
                syncedItem("i-done-butter", localList.id, "Butter").copy(done = true, doneAt = 9L),
            )
        )
        val result = Lists.addMany(
            state,
            localList.id,
            listOf("MILK", "Eggs", "", "  ", "EGGS", "Butter", "Tea"),
            2_000L,
        )
        assertEquals(2, result.added)
        assertEquals(listOf("MILK", "Butter"), result.existing)
        assertEquals(
            listOf("Eggs", "Tea"),
            result.state.items.filter { it.created == 2_000L }.map { it.title },
        )
        // The done "Butter" stays done: adding never revives it.
        val butter = result.state.items.first { it.id == "i-done-butter" }
        assertTrue(butter.done)
        assertEquals(9L, butter.doneAt)
    }

    @Test
    fun `addItem does not revive a matching done item`() {
        val done = syncedItem("i-done", localList.id, "Milk", dirty = setOf(ItemField.TITLE)).copy(
            done = true,
            doneAt = 900L,
            note = "oat",
            labels = listOf("Errand", "Town"),
            dueDay = 20_600L,
        )
        val state = Lists.addItem(baseState(items = listOf(done)), localList.id, "  MILK \n ", 5_000L)
        assertEquals(2, state.items.size)
        val stillDone = state.items.first { it.id == "i-done" }
        assertTrue(stillDone.done)
        assertEquals(900L, stillDone.doneAt)
        assertEquals("oat", stillDone.note)
        val added = state.items.first { it.id != "i-done" }
        assertEquals("MILK", added.title)
        assertFalse(added.done)
    }

    @Test
    fun `addItem applies a due day to the new item`() {
        val done = syncedItem("i-done", localList.id, "rent").copy(
            done = true,
            doneAt = 5L,
            dueDay = 100L,
        )
        val state = Lists.addItem(baseState(items = listOf(done)), localList.id, "RENT", 7L, 20_700L)
        assertEquals(2, state.items.size)
        val added = state.items.first { it.id != "i-done" }
        assertEquals(20_700L, added.dueDay)
        assertEquals(7L, added.updated)
        assertTrue(state.items.first { it.id == "i-done" }.done)
    }

    @Test
    fun `addItem always creates a new item, never touching done ones`() {
        fun done(id: String, at: Long) = syncedItem(id, localList.id, "tea").copy(done = true, doneAt = at)
        val state = baseState(
            items = listOf(done("i-old", 100L), done("i-new", 300L), done("i-mid", 200L)),
        )
        val added = Lists.addItem(state, localList.id, "  tea ", 500L)
        assertEquals(4, added.items.size)
        assertEquals(3, added.items.count { it.done })
        assertEquals(500L, added.items.first { !it.done }.created)
    }

    @Test
    fun `addItem ignores a done item of another list`() {
        val elsewhere = localItem("i-other", shopping.id, "Eggs").copy(done = true, doneAt = 1L)
        val withOther = Lists.addItem(baseState(items = listOf(elsewhere)), localList.id, "eggs", 9L)
        assertEquals(2, withOther.items.size)
        assertTrue(withOther.items.first { it.id == "i-other" }.done)
        assertEquals(localList.id, withOther.items.last().listId)
    }

    @Test
    fun `addItem leaves open duplicate skipping to addMany`() {
        val state = baseState(items = listOf(localItem("i-open", localList.id, "Milk")))
        val added = Lists.addItem(state, localList.id, "MILK", 5L)
        assertEquals(2, added.items.size)
    }

    @Test
    fun `addMany never revives a done match and reports it`() {
        val done = syncedItem("i-done", localList.id, "Butter").copy(done = true, doneAt = 5L)
        val state = baseState(items = listOf(done))
        val result = Lists.addMany(
            state,
            localList.id,
            listOf("butter", "  BUTTER ", "Tea"),
            2_000L,
            dueDay = 20_700L,
        )
        assertEquals(1, result.added)
        assertEquals(listOf("butter"), result.existing)
        val stillDone = result.state.items.first { it.id == "i-done" }
        assertTrue(stillDone.done)
        assertEquals(5L, stillDone.doneAt)
        assertEquals(20_700L, result.state.items.first { it.title == "Tea" }.dueDay)
    }

    @Test
    fun `addMany skips an open duplicate and reports it`() {
        val open = localItem("i-open", localList.id, "Milk")
        val state = baseState(items = listOf(open))
        val result = Lists.addMany(state, localList.id, listOf("MILK"), 2_000L)
        assertEquals(0, result.added)
        assertEquals(listOf("MILK"), result.existing)
        assertEquals(state, result.state)
    }

    @Test
    fun `addMany on unknown or deleted list adds nothing`() {
        val result = Lists.addMany(baseState(), "l-missing", listOf("x"), 1L)
        assertEquals(0, result.added)
        assertEquals(baseState(), result.state)
        val withDeleted = baseState(lists = baseState().lists + TodoList(id = "l-dead", title = "Dead", deleted = true))
        val dead = Lists.addMany(withDeleted, "l-dead", listOf("x"), 1L)
        assertEquals(0, dead.added)
        assertEquals(withDeleted, dead.state)
    }

    // ------------------------------------------------------- pick and checkout

    @Test
    fun `pickItem marks an open item picked and PICKED dirty`() {
        val item = syncedItem("i-1", localList.id, "Potato")
        val state = Lists.pickItem(baseState(items = listOf(item)), "i-1", 10L)
        val picked = state.items.single()
        assertTrue(picked.picked)
        assertFalse(picked.done)
        assertEquals(setOf(ItemField.PICKED), picked.dirtyFields)
        assertEquals(10L, picked.updated)
    }

    @Test
    fun `unpickItem returns it to plain open`() {
        val item = syncedItem("i-1", localList.id, "Potato").copy(picked = true)
        val state = Lists.unpickItem(baseState(items = listOf(item)), "i-1", 10L)
        val open = state.items.single()
        assertFalse(open.picked)
        assertEquals(setOf(ItemField.PICKED), open.dirtyFields)
    }

    @Test
    fun `pick and unpick refuse done, deleted, unknown and no-op items`() {
        val done = syncedItem("i-done", localList.id, "Potato").copy(done = true, doneAt = 1L)
        val deleted = syncedItem("i-del", localList.id, "Potato").copy(deleted = true)
        val open = syncedItem("i-open", localList.id, "Potato")
        val state = baseState(items = listOf(done, deleted, open))
        assertEquals(state, Lists.pickItem(state, "i-done", 10L))
        assertEquals(state, Lists.pickItem(state, "i-del", 10L))
        assertEquals(state, Lists.pickItem(state, "i-missing", 10L))
        assertEquals(state, Lists.unpickItem(state, "i-open", 10L))
        val picked = Lists.pickItem(state, "i-open", 10L)
        assertEquals(picked, Lists.pickItem(picked, "i-open", 20L))
    }

    @Test
    fun `a never-synced picked item keeps the full dirty set`() {
        val state = Lists.pickItem(baseState(items = listOf(localItem("i-1", localList.id, "Potato"))), "i-1", 10L)
        assertEquals(ItemField.ALL, state.items.single().dirtyFields)
    }

    @Test
    fun `checkout completes every picked item of the list and nothing else`() {
        val pickedA = syncedItem("i-a", localList.id, "Potato").copy(picked = true)
        val pickedB = syncedItem("i-b", localList.id, "Onion").copy(picked = true)
        val open = syncedItem("i-open", localList.id, "Milk")
        val elsewhere = syncedItem("i-other", shopping.id, "Potato").copy(picked = true)
        val state = baseState(items = listOf(pickedA, pickedB, open, elsewhere))
        val result = Lists.checkout(state, localList.id, 50L)
        val checkedOut = result.state
        assertEquals(listOf("i-a", "i-b"), result.items.map { it.id })
        for (id in listOf("i-a", "i-b")) {
            val item = checkedOut.items.first { it.id == id }
            assertTrue(item.done)
            assertFalse(item.picked)
            assertEquals(50L, item.doneAt)
            assertEquals(setOf(ItemField.PICKED, ItemField.DONE), item.dirtyFields)
        }
        val stillOpen = checkedOut.items.first { it.id == "i-open" }
        assertFalse(stillOpen.done)
        assertFalse(stillOpen.picked)
        assertEquals(emptySet<ItemField>(), stillOpen.dirtyFields)
        assertFalse(checkedOut.items.first { it.id == "i-other" }.done)
    }

    @Test
    fun `completing a picked item clears the pick and marks both fields`() {
        val item = syncedItem("i-1", localList.id, "Potato").copy(picked = true)
        val state = Lists.toggleDone(baseState(items = listOf(item)), "i-1", 10L)
        val done = state.items.single()
        assertTrue(done.done)
        assertFalse(done.picked)
        assertEquals(setOf(ItemField.PICKED, ItemField.DONE), done.dirtyFields)
    }

    @Test
    fun `visibleItems orders untouched, then picked, then done`() {
        val done = syncedItem("i-done", localList.id, "C").copy(done = true, doneAt = 9L)
        val picked = syncedItem("i-picked", localList.id, "B").copy(picked = true, created = 2L)
        val open = syncedItem("i-open", localList.id, "A").copy(created = 3L)
        val state = baseState(items = listOf(done, picked, open))
        assertEquals(
            listOf("i-open", "i-picked", "i-done"),
            Lists.visibleItems(state, localList.id).map { it.id },
        )
        assertEquals(1, Lists.pickedCount(state, localList.id))
    }

    // ------------------------------------------------------------ suggestions

    @Test
    fun `suggestions rank exact, then prefix, then substring ignoring case`() {
        val state = baseState(
            items = listOf(
                localItem("i-1", localList.id, "Sweet potato"),
                localItem("i-2", localList.id, "Potato"),
                localItem("i-3", localList.id, "Potato chips"),
                localItem("i-4", localList.id, "Milk"),
            ),
        )
        assertEquals(
            listOf("Potato", "Potato chips", "Sweet potato"),
            Lists.suggestions(state, localList.id, "POT").map { it.title },
        )
    }

    @Test
    fun `suggestions prefer an open item over a done one of the same title`() {
        val done = syncedItem("i-done", localList.id, "Potato").copy(done = true, doneAt = 5L)
        val open = syncedItem("i-open", localList.id, "Potato").copy(created = 9L)
        val state = baseState(items = listOf(done, open))
        assertEquals(listOf("i-open"), Lists.suggestions(state, localList.id, "pot").map { it.id })
        val doneOnly = baseState(items = listOf(done))
        assertEquals(listOf("i-done"), Lists.suggestions(doneOnly, localList.id, "pot").map { it.id })
    }

    @Test
    fun `suggestions only read the list, skip deleted items and cap at the limit`() {
        val state = baseState(
            items = listOf(
                localItem("i-1", localList.id, "Potato"),
                localItem("i-2", localList.id, "Potatoes"),
                localItem("i-3", localList.id, "Potato salad"),
                localItem("i-4", localList.id, "Potato bread"),
                localItem("i-del", localList.id, "Potato mash").copy(deleted = true),
                localItem("i-other", shopping.id, "Potato"),
            ),
        )
        assertEquals(3, Lists.suggestions(state, localList.id, "potato").size)
        assertTrue(Lists.suggestions(state, localList.id, "potato").none { it.id == "i-del" })
        assertTrue(Lists.suggestions(state, localList.id, "potato").none { it.id == "i-other" })
        assertTrue(Lists.suggestions(state, localList.id, "   ").isEmpty())
    }

    // ---------------------------------------------------------- dirty rules

    @Test
    fun `a never-synced item keeps the full dirty set through every mutation`() {
        var state = baseState(items = listOf(localItem("i-1", localList.id, "t")))
        state = Lists.toggleDone(state, "i-1", 10L)
        assertEquals(ItemField.ALL, state.items.single().dirtyFields)
        state = Lists.edit(state, "i-1", "new", "note", 20_600L, 11L)
        assertEquals(ItemField.ALL, state.items.single().dirtyFields)
        state = Lists.moveItem(state, "i-1", shopping.id, 12L)
        val moved = state.items.single()
        assertEquals(ItemField.ALL, moved.dirtyFields)
        assertEquals(shopping.id, moved.listId)
    }

    @Test
    fun `a synced item accumulates only the fields that changed`() {
        var state = baseState(
            items = listOf(
                syncedItem("i-1", localList.id, "t", dirty = setOf(ItemField.TITLE)),
            )
        )
        state = Lists.toggleDone(state, "i-1", 10L)
        assertEquals(setOf(ItemField.TITLE, ItemField.DONE), state.items.single().dirtyFields)
        assertEquals(true, state.items.single().done)
        assertEquals(10L, state.items.single().doneAt)

        state = Lists.edit(state, "i-1", "t", "a note", 20_600L, 11L)
        val edited = state.items.single()
        assertEquals(setOf(ItemField.TITLE, ItemField.DONE, ItemField.NOTE, ItemField.DUE), edited.dirtyFields)
        assertEquals("a note", edited.note)
        assertEquals(20_600L, edited.dueDay)
        assertEquals(11L, edited.updated)
    }

    @Test
    fun `toggleDone sets and clears doneAt`() {
        val done = syncedItem("i-1", localList.id, "t").copy(done = true, doneAt = 5L)
        var state = baseState(items = listOf(done))
        state = Lists.toggleDone(state, "i-1", 10L)
        val reopened = state.items.single()
        assertFalse(reopened.done)
        assertNull(reopened.doneAt)
        state = Lists.toggleDone(state, "i-1", 20L)
        assertTrue(state.items.single().done)
        assertEquals(20L, state.items.single().doneAt)
    }

    @Test
    fun `markDoneOnce completes an open item`() {
        val state = baseState(items = listOf(localItem("i-1", localList.id, "t")))
        val done = Lists.markDoneOnce(state, "i-1", 10L)
        assertTrue(done.items.single().done)
        assertEquals(10L, done.items.single().doneAt)
        assertEquals(10L, done.items.single().updated)
    }

    @Test
    fun `markDoneOnce leaves an already-done item done on a double tap`() {
        val alreadyDone = localItem("i-1", localList.id, "t").copy(done = true, doneAt = 5L)
        val state = baseState(items = listOf(alreadyDone))
        assertEquals(state, Lists.markDoneOnce(state, "i-1", 10L))
    }

    @Test
    fun `markDoneOnce ignores deleted and unknown items`() {
        val deleted = baseState(items = listOf(localItem("i-1", localList.id, "t").copy(deleted = true)))
        assertEquals(deleted, Lists.markDoneOnce(deleted, "i-1", 10L))
        val open = baseState(items = listOf(localItem("i-1", localList.id, "t")))
        assertEquals(open, Lists.markDoneOnce(open, "i-none", 10L))
    }

    @Test
    fun `undoDoneOnce reopens a done item`() {
        val alreadyDone = localItem("i-1", localList.id, "t").copy(done = true, doneAt = 5L)
        val state = baseState(items = listOf(alreadyDone))
        val reopened = Lists.undoDoneOnce(state, "i-1", 10L)
        assertFalse(reopened.items.single().done)
        assertNull(reopened.items.single().doneAt)
        assertEquals(10L, reopened.items.single().updated)
    }

    @Test
    fun `undoDoneOnce never ticks an open item`() {
        val state = baseState(items = listOf(localItem("i-1", localList.id, "t")))
        assertEquals(state, Lists.undoDoneOnce(state, "i-1", 10L))
    }

    @Test
    fun `undoDoneOnce ignores a deleted done item and unknown ids`() {
        val deleted = baseState(
            items = listOf(localItem("i-1", localList.id, "t").copy(done = true, doneAt = 5L, deleted = true))
        )
        assertEquals(deleted, Lists.undoDoneOnce(deleted, "i-1", 10L))
        val done = baseState(items = listOf(localItem("i-1", localList.id, "t").copy(done = true, doneAt = 5L)))
        assertEquals(done, Lists.undoDoneOnce(done, "i-none", 10L))
    }

    @Test
    fun `edit keeps the old title when the new one is blank and caps the note at 2000`() {
        val state = baseState(items = listOf(syncedItem("i-1", localList.id, "keep me")))
        val longNote = "x".repeat(2_500)
        val edited = Lists.edit(state, "i-1", "   ", longNote, null, 5L).items.single()
        assertEquals("keep me", edited.title)
        assertEquals(2_000, edited.note.length)
    }

    @Test
    fun `edit with no actual change leaves the state untouched`() {
        val item = syncedItem("i-1", localList.id, "same", dirty = setOf(ItemField.TITLE)).copy(note = "n", dueDay = 7L)
        val state = baseState(items = listOf(item))
        assertEquals(state, Lists.edit(state, "i-1", "same", "n", 7L, 99L))
        // Unknown id: unchanged too.
        assertEquals(state, Lists.edit(state, "i-none", "x", "y", null, 99L))
    }

    @Test
    fun `moveItem ignores the same list and unknown lists`() {
        val state = baseState(items = listOf(syncedItem("i-1", localList.id, "t")))
        assertEquals(state, Lists.moveItem(state, "i-1", localList.id, 5L))
        assertEquals(state, Lists.moveItem(state, "i-1", "l-missing", 5L))
        assertEquals(state, Lists.moveItem(state, "i-none", shopping.id, 5L))
    }

    @Test
    fun `moveItem rejects a deleted target list and a deleted item`() {
        val item = syncedItem("i-1", localList.id, "t")
        val withDeadList = baseState(
            lists = baseState().lists + TodoList(id = "l-dead", title = "Dead", position = 9, deleted = true),
            items = listOf(item),
        )
        assertEquals(withDeadList, Lists.moveItem(withDeadList, "i-1", "l-dead", 5L))
        val withDeletedItem = baseState(items = listOf(item.copy(deleted = true)))
        assertEquals(withDeletedItem, Lists.moveItem(withDeletedItem, "i-1", shopping.id, 5L))
    }

    @Test
    fun `toggleDone and edit leave a deleted item unchanged`() {
        val state = baseState(items = listOf(syncedItem("i-1", localList.id, "t").copy(deleted = true)))
        assertEquals(state, Lists.toggleDone(state, "i-1", 5L))
        assertEquals(state, Lists.edit(state, "i-1", "new", "note", 7L, 5L))
    }

    // --------------------------------------------------------------- delete

    @Test
    fun `a never-synced local item is removed outright`() {
        val state = baseState(items = listOf(localItem("i-1", localList.id, "t")))
        val deleted = Lists.deleteItem(state, "i-1", 5L)
        assertTrue(deleted.items.isEmpty())
    }

    @Test
    fun `a synced item becomes a tombstone`() {
        val state = baseState(items = listOf(syncedItem("i-1", localList.id, "t")))
        val deleted = Lists.deleteItem(state, "i-1", 5L).items.single()
        assertTrue(deleted.deleted)
        assertEquals(5L, deleted.updated)
    }

    @Test
    fun `a local item whose create was already attempted becomes a tombstone`() {
        val state = baseState(items = listOf(localItem("i-1", localList.id, "t").copy(createAttempted = true)))
        val deleted = Lists.deleteItem(state, "i-1", 5L).items.single()
        assertTrue(deleted.deleted)
        assertEquals(5L, deleted.updated)
    }

    @Test
    fun `deleting an unknown item changes nothing`() {
        val state = baseState(items = listOf(localItem("i-1", localList.id, "t")))
        assertEquals(state, Lists.deleteItem(state, "i-none", 5L))
    }

    @Test
    fun `restoreItem replaces by id or re-adds`() {
        val snapshot = localItem("i-1", localList.id, "before")
        val state = baseState(items = listOf(localItem("i-1", localList.id, "after")))
        assertEquals("before", Lists.restoreItem(state, snapshot, 5L).items.single().title)
        val readded = Lists.restoreItem(baseState(), snapshot, 5L).items.single()
        assertEquals("before", readded.title)
        // A row that no longer exists comes back as a NEW item.
        assertNull(readded.serverId)
        assertEquals(ItemField.ALL, readded.dirtyFields)
        assertFalse(readded.deleted)
        assertEquals(5L, readded.updated)
    }

    @Test
    fun `restoreItem re-adds a row the sync removed as a brand new item`() {
        // A snapshot from before the sync may carry an identity the server
        // no longer honours; the re-added row must not resurrect it.
        val snapshot = syncedItem("i-gone", localList.id, "old").copy(serverUpdated = "w-1")
        val restored = Lists.restoreItem(baseState(), snapshot, 50L).items.single()
        assertEquals("old", restored.title)
        assertNull(restored.serverId)
        assertFalse(restored.createAttempted)
        assertEquals("", restored.serverUpdated)
        assertEquals(ItemField.ALL, restored.dirtyFields)
        assertFalse(restored.deleted)
        assertEquals(50L, restored.updated)
    }

    @Test
    fun `restoreItem keeps the current server identity and marks only the changed fields dirty`() {
        val snapshot = syncedItem("i-1", localList.id, "old title").copy(
            note = "old note",
            dueDay = 20_600L,
            dirtyFields = emptySet(),
        )
        // Same item id, but the server row and content changed since the snapshot.
        val current = syncedItem("i-1", shopping.id, "new title", dirty = setOf(ItemField.LIST))
            .copy(note = "new note", serverId = 999L, createAttempted = true, serverUpdated = "w-9")
        val state = baseState(items = listOf(current))
        val restored = Lists.restoreItem(state, snapshot, 50L).items.single()
        // Snapshot content comes back…
        assertEquals("old title", restored.title)
        assertEquals("old note", restored.note)
        assertEquals(20_600L, restored.dueDay)
        assertEquals(localList.id, restored.listId)
        // …but the server identity the item has NOW is kept.
        assertEquals(999L, restored.serverId)
        assertTrue(restored.createAttempted)
        assertEquals("w-9", restored.serverUpdated)
        assertEquals(50L, restored.updated)
        // Current dirty set (LIST) plus every field that differs from the snapshot.
        assertEquals(
            setOf(ItemField.LIST, ItemField.TITLE, ItemField.NOTE, ItemField.DUE),
            restored.dirtyFields,
        )
    }

    @Test
    fun `restoreItem on a never-synced item keeps the full dirty set`() {
        val snapshot = localItem("i-1", localList.id, "before")
        val state = baseState(items = listOf(localItem("i-1", localList.id, "after")))
        val restored = Lists.restoreItem(state, snapshot, 7L).items.single()
        assertEquals("before", restored.title)
        assertNull(restored.serverId)
        assertEquals(ItemField.ALL, restored.dirtyFields)
        assertEquals(7L, restored.updated)
    }

    @Test
    fun `restoreItem with no differing content keeps the dirty set as it is`() {
        val snapshot = syncedItem("i-1", localList.id, "same", dirty = setOf(ItemField.TITLE))
            .copy(note = "n", dueDay = 7L)
        val current = syncedItem("i-1", localList.id, "same", dirty = setOf(ItemField.TITLE))
            .copy(note = "n", dueDay = 7L)
        val state = baseState(items = listOf(current))
        val restored = Lists.restoreItem(state, snapshot, 9L).items.single()
        assertEquals(setOf(ItemField.TITLE), restored.dirtyFields)
        assertEquals(9L, restored.updated)
    }

    @Test
    fun `restoreList re-adds a removed local list and its removed items`() {
        val itemA = localItem("i-a", localList.id, "a")
        val itemB = localItem("i-b", localList.id, "b")
        val before = baseState(items = listOf(itemA, itemB))
        val afterDelete = Lists.deleteList(before, localList.id, 5L)
        assertNull(afterDelete.lists.firstOrNull { it.id == localList.id })
        val restored = Lists.restoreList(afterDelete, localList, listOf(itemA, itemB), 10L)
        assertEquals(localList.id, restored.lists.first { it.id == localList.id }.id)
        assertEquals(setOf("i-a", "i-b"), restored.items.map { it.id }.toSet())
        // The re-added rows are new items, stamped with the restore time.
        assertEquals(10L, restored.items.first { it.id == "i-a" }.updated)
        assertEquals(ItemField.ALL, restored.items.first { it.id == "i-a" }.dirtyFields)
    }

    @Test
    fun `restoreList un-tombstones a synced list and its items keeping server identity`() {
        val item = syncedItem("i-s", shopping.id, "s")
        val before = baseState(items = listOf(item))
        val afterDelete = Lists.deleteList(before, shopping.id, 5L)
        assertTrue(afterDelete.lists.first { it.id == shopping.id }.deleted)
        assertTrue(afterDelete.items.single().deleted)
        val restored = Lists.restoreList(afterDelete, shopping, listOf(item), 50L)
        val list = restored.lists.first { it.id == shopping.id }
        assertFalse(list.deleted)
        assertEquals(shopping.serverId, list.serverId)
        assertTrue(list.dirty)
        val restoredItem = restored.items.single()
        assertFalse(restoredItem.deleted)
        assertEquals(item.serverId, restoredItem.serverId)
        assertEquals(item.serverUpdated, restoredItem.serverUpdated)
        assertEquals(50L, restoredItem.updated)
    }

    @Test
    fun `restoreList re-adds a vanished list row as a new local list`() {
        // The server deleted the list and the sync removed the row: the undo
        // brings it back as a new local list, without the stale identity.
        val snapshot = shopping.copy(serverId = 42L, deleted = false)
        val restored = Lists.restoreList(baseState(lists = listOf(inbox)), snapshot, emptyList(), 7L)
        val list = restored.lists.first { it.id == shopping.id }
        assertFalse(list.deleted)
        assertNull("the snapshot's server id is worthless now", list.serverId)
        assertTrue(list.dirty)
    }

    @Test
    fun `restoreList un-tombstones a vanished list without a stale server id`() {
        // A list the sync tombstoned as vanished (deleted, no server id).
        val vanished = shopping.copy(deleted = true, serverId = null)
        val state = baseState(lists = listOf(inbox, vanished))
        val restored = Lists.restoreList(state, shopping, emptyList(), 7L)
        val list = restored.lists.first { it.id == shopping.id }
        assertFalse(list.deleted)
        assertNull(list.serverId)
        assertTrue(list.dirty)
    }

    @Test
    fun `restoreItem keeps the current labels instead of the snapshot's`() {
        val snapshot = syncedItem("i-1", localList.id, "old title").copy(labels = listOf("stale"))
        val current = syncedItem("i-1", localList.id, "new title").copy(labels = listOf("fresh"))
        val state = baseState(items = listOf(current))
        val restored = Lists.restoreItem(state, snapshot, 50L).items.single()
        assertEquals("labels are server-owned, the current ones stay", listOf("fresh"), restored.labels)
        assertEquals("old title", restored.title)
    }

    @Test
    fun `restoreList keeps the current parent and a parent difference alone does not dirty`() {
        // The pull moved the list under project 9 after the snapshot was taken.
        val snapshot = shopping.copy(parentServerId = null, deleted = false, dirty = false)
        val current = shopping.copy(parentServerId = 9L, deleted = false, dirty = false)
        val state = baseState(lists = listOf(inbox, current))
        val restored = Lists.restoreList(state, snapshot, emptyList(), 7L)
        val list = restored.lists.first { it.id == shopping.id }
        assertEquals("the parent is server-owned", 9L, list.parentServerId)
        assertFalse("a parent difference must not dirty the list", list.dirty)
        // A real content difference still dirties the list.
        val renamed = Lists.restoreList(state, shopping.copy(title = "Renamed", parentServerId = 9L), emptyList(), 8L)
        assertTrue(renamed.lists.first { it.id == shopping.id }.dirty)
    }

    @Test
    fun `restoreList does not resurrect a stale list server id`() {
        val snapshotList = shopping.copy(serverId = 42L, deleted = false)
        val currentList = shopping.copy(serverId = 99L, deleted = true)
        val state = baseState(lists = listOf(inbox, currentList))
        val restored = Lists.restoreList(state, snapshotList, emptyList(), 7L)
        assertEquals(99L, restored.lists.first { it.id == shopping.id }.serverId)
    }

    @Test
    fun `restoreList leaves newer edits on other entities alone`() {
        val deleted = localItem("i-del", localList.id, "d")
        val kept = localItem("i-keep", shopping.id, "old")
        val afterDelete = Lists.deleteList(baseState(items = listOf(deleted, kept)), localList.id, 5L)
        // A newer edit lands after the delete and must survive the restore.
        val newer = Lists.edit(afterDelete, "i-keep", "new", "note", null, 20L)
        val restored = Lists.restoreList(newer, localList, listOf(deleted), 30L)
        val current = restored.items.first { it.id == "i-keep" }
        assertEquals("new", current.title)
        assertEquals("note", current.note)
    }

    @Test
    fun `clearDone deletes only the done items of that list`() {
        val state = baseState(
            items = listOf(
                localItem("i-done-1", localList.id, "d1").copy(done = true, doneAt = 1L),
                localItem("i-open", localList.id, "o"),
                localItem("i-done-other", shopping.id, "d2").copy(done = true, doneAt = 2L),
                localItem("i-done-dead", localList.id, "d3").copy(done = true, doneAt = 3L, deleted = true),
                syncedItem("i-done-synced", localList.id, "d4").copy(done = true, doneAt = 4L),
            )
        )
        val cleared = Lists.clearDone(state, localList.id, 50L)
        val ids = cleared.items.map { it.id }
        assertFalse("i-done-1" in ids)
        assertTrue("i-open" in ids)
        assertTrue("i-done-other" in ids)
        assertTrue("i-done-dead" in ids)
        assertTrue(cleared.items.first { it.id == "i-done-synced" }.deleted)
    }

    // ------------------------------------------------------------ list CRUD

    @Test
    fun `addList refuses blank and case-insensitive duplicates`() {
        val state = baseState()
        assertNull(Lists.addList(state, "  ").list)
        assertNull(Lists.addList(state, "shopping").list)
        assertEquals(state, Lists.addList(state, "Shopping").state)
        val result = Lists.addList(state, "Groceries")
        val list = result.list!!
        assertEquals("Groceries", list.title)
        assertEquals(3, list.position) // max position + 1
        assertTrue(list.dirty)
        assertTrue(list.id.startsWith("l-"))
        assertNull(list.serverId)
        assertTrue(result.state.lists.any { it.id == list.id })
    }

    @Test
    fun `addList position is max plus one even with gaps`() {
        val state = baseState(lists = listOf(inbox.copy(position = 0), shopping.copy(position = 40)))
        assertEquals(41, Lists.addList(state, "New").list!!.position)
    }

    @Test
    fun `addList and renameList clean the title and cap it at 300 chars`() {
        val added = Lists.addList(baseState(), "  tidy   up\n the  room  ")
        assertEquals("tidy up the room", added.list!!.title)
        val capped = Lists.addList(baseState(), "x".repeat(350))
        assertEquals(300, capped.list!!.title.length)
        val renamed = Lists.renameList(baseState(), localList.id, "  tidy   up\n the  room  ")
        assertEquals("tidy up the room", renamed.lists.first { it.id == localList.id }.title)
        val renamedCapped = Lists.renameList(baseState(), localList.id, "y".repeat(350))
        assertEquals(300, renamedCapped.lists.first { it.id == localList.id }.title.length)
    }

    @Test
    fun `renameList enforces uniqueness and marks the list dirty`() {
        val state = baseState()
        assertEquals(state, Lists.renameList(state, localList.id, "shopping"))
        assertEquals(state, Lists.renameList(state, localList.id, "  "))
        assertEquals(state, Lists.renameList(state, "l-missing", "Whatever"))
        val renamed = Lists.renameList(state, localList.id, "Chores")
        assertEquals("Chores", renamed.lists.first { it.id == localList.id }.title)
        assertTrue(renamed.lists.first { it.id == localList.id }.dirty)
        // A rename to the title it already has changes nothing and adds no dirty flag.
        val back = Lists.renameList(state, localList.id, "Errands")
        assertFalse(back.lists.first { it.id == localList.id }.dirty)
    }

    @Test
    fun `the Inbox cannot be renamed or deleted`() {
        val state = baseState()
        assertEquals(state, Lists.renameList(state, inbox.id, "Not Inbox"))
        assertEquals(state, Lists.deleteList(state, inbox.id, 5L))
    }

    @Test
    fun `deleting a local list removes it and its items`() {
        val state = baseState(
            items = listOf(
                localItem("i-1", localList.id, "a"),
                localItem("i-2", shopping.id, "b"),
            )
        )
        val deleted = Lists.deleteList(state, localList.id, 5L)
        assertNull(deleted.lists.firstOrNull { it.id == localList.id })
        assertTrue(deleted.items.none { it.listId == localList.id })
        assertEquals("b", deleted.items.single().title)
    }

    @Test
    fun `deleting a synced list and its items marks them all deleted`() {
        val state = baseState(
            items = listOf(
                syncedItem("i-1", shopping.id, "a"),
                syncedItem("i-2", localList.id, "b"),
            )
        )
        val deleted = Lists.deleteList(state, shopping.id, 5L)
        assertTrue(deleted.lists.first { it.id == shopping.id }.deleted)
        val listItems = deleted.items.filter { it.listId == shopping.id }
        assertEquals(1, listItems.size)
        assertTrue(listItems.single().deleted)
        assertEquals(5L, listItems.single().updated)
        assertFalse(deleted.items.first { it.id == "i-2" }.deleted)
    }

    @Test
    fun `deleteList on unknown id changes nothing`() {
        assertEquals(baseState(), Lists.deleteList(baseState(), "l-missing", 5L))
    }

    @Test
    fun `deleting a local list tombstones the items the server may know about`() {
        val state = baseState(
            items = listOf(
                localItem("i-local", localList.id, "a"),
                localItem("i-attempted", localList.id, "b").copy(createAttempted = true),
                syncedItem("i-synced", localList.id, "c"),
                localItem("i-other", shopping.id, "d"),
            )
        )
        val deleted = Lists.deleteList(state, localList.id, 5L)
        assertNull(deleted.lists.firstOrNull { it.id == localList.id })
        val byId = deleted.items.associateBy { it.id }
        // Never-synced: removed outright.
        assertFalse("i-local" in byId)
        // Create already attempted: tombstone the sync still has to push.
        assertTrue(byId.getValue("i-attempted").deleted)
        assertEquals(5L, byId.getValue("i-attempted").updated)
        // Known to the server: tombstone too.
        assertTrue(byId.getValue("i-synced").deleted)
        assertEquals(5L, byId.getValue("i-synced").updated)
        // Another list's item is untouched.
        assertFalse(byId.getValue("i-other").deleted)
    }

    // -------------------------------------------------------------- lookup

    @Test
    fun `findListByTitle is case-insensitive and skips deleted lists`() {
        val state = baseState(
            lists = baseState().lists + TodoList(id = "l-dead", title = "Deleted One", deleted = true),
        )
        assertEquals(localList.id, Lists.findListByTitle(state, "  errands ")!!.id)
        assertEquals(shopping.id, Lists.findListByTitle(state, "SHOPPING")!!.id)
        assertNull(Lists.findListByTitle(state, "Deleted One"))
        assertNull(Lists.findListByTitle(state, "  "))
        assertNull(Lists.findListByTitle(state, "nope"))
    }

    @Test
    fun `inbox prefers the isInbox flag and falls back to the title`() {
        assertEquals(inbox.id, Lists.inbox(baseState())!!.id)
        val fallback = baseState(
            lists = listOf(TodoList(id = "l-x", title = "My Inbox", position = 0)),
        )
        assertNull(Lists.inbox(fallback))
        val titled = fallback.copy(
            lists = listOf(TodoList(id = "l-y", title = "Inbox", position = 0)),
        )
        assertEquals("l-y", Lists.inbox(titled)!!.id)
        val deleted = baseState(lists = listOf(inbox.copy(deleted = true)))
        assertNull(Lists.inbox(deleted))
    }

    @Test
    fun `seedIfEmpty creates Inbox and Shopping exactly once`() {
        val empty = ListsState()
        val seeded = Lists.seedIfEmpty(empty)
        assertEquals(2, seeded.lists.size)
        val first = seeded.lists[0]
        val second = seeded.lists[1]
        assertEquals("Inbox", first.title)
        assertTrue(first.isInbox)
        assertEquals(0, first.position)
        assertEquals("Shopping", second.title)
        assertFalse(second.isInbox)
        assertEquals(1, second.position)
        assertTrue(first.dirty && second.dirty)

        val again = Lists.seedIfEmpty(seeded)
        assertEquals(seeded, again)

        assertEquals(baseState(), Lists.seedIfEmpty(baseState()))
    }

    // ------------------------------------------------------------- viewing

    @Test
    fun `visibleItems shows open items by created ascending, then done by doneAt descending`() {
        val items = listOf(
            syncedItem("i-open-2", shopping.id, "open2").copy(created = 20L),
            syncedItem("i-done-1", shopping.id, "done1").copy(done = true, doneAt = 100L, created = 5L),
            syncedItem("i-dead", shopping.id, "dead").copy(deleted = true, created = 1L),
            syncedItem("i-open-1", shopping.id, "open1").copy(created = 10L),
            syncedItem("i-done-2", shopping.id, "done2").copy(done = true, doneAt = 200L, created = 2L),
            syncedItem("i-other", localList.id, "other").copy(created = 1L),
        )
        val visible = Lists.visibleItems(baseState(items = items), shopping.id)
        assertEquals(listOf("open1", "open2", "done2", "done1"), visible.map { it.title })
    }

    @Test
    fun `openCount counts not-deleted open items of the list`() {
        val items = listOf(
            localItem("i-1", shopping.id, "a"),
            localItem("i-2", shopping.id, "b").copy(done = true, doneAt = 1L),
            localItem("i-3", shopping.id, "c").copy(deleted = true),
            localItem("i-4", localList.id, "d"),
        )
        assertEquals(1, Lists.openCount(baseState(items = items), shopping.id))
    }
}
