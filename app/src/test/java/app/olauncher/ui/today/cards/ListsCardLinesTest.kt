package app.olauncher.ui.today.cards

import app.olauncher.lists.Lists
import app.olauncher.lists.ListsState
import app.olauncher.lists.TodayListsChoice
import app.olauncher.lists.TodoItem
import app.olauncher.lists.TodoList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure Today-card selection and settings encoding; no Android context. */
class ListsCardLinesTest {

    private val inbox = TodoList(id = "l-inbox", title = "Inbox", position = 0, isInbox = true)
    private val shopping = TodoList(id = "l-shopping", title = "Shopping", position = 1)
    private val errands = TodoList(id = "l-errands", title = "Errands", position = 2)
    private val garden = TodoList(id = "l-garden", title = "Garden", position = 3)
    private val checklists = TodoList(id = "l-checklists", serverId = 70, title = "Checklists", position = 4)
    private val packing = TodoList(id = "l-packing", serverId = 71, parentServerId = 70, title = "Packing", position = 5)
    private val all = listOf(inbox, shopping, errands, garden, checklists, packing)

    private fun item(
        id: String,
        list: TodoList,
        title: String = "item-$id",
        doneAt: Long? = null,
        deleted: Boolean = false,
        created: Long = 1_000L + id.hashCode().toLong(),
    ) = TodoItem(
        id = id,
        listId = list.id,
        title = title,
        done = doneAt != null,
        doneAt = doneAt,
        created = created,
        updated = created,
        deleted = deleted,
    )

    private fun state(items: List<TodoItem>, lists: List<TodoList> = all) =
        ListsState(lists = lists, items = items)

    private fun choice(vararg pairs: Pair<String, Int>) =
        TodayListsChoice.of(pairs.map { TodayListsChoice.entry(it.first, it.second) })

    private fun titles(block: ListsCardLines.Block) = block.items.map { it.title }

    @Test
    fun `default is Shopping with its open count and three items, never the Inbox`() {
        val state = state(
            listOf(item("i1", inbox, created = 1)) +
                (1..5).map { item("s$it", shopping, created = it.toLong()) },
        )
        val blocks = ListsCardLines.select(state, TodayListsChoice.default())

        assertEquals(1, blocks.size)
        assertEquals(shopping.id, blocks[0].listId)
        assertEquals("Shopping", blocks[0].title)
        assertEquals(5, blocks[0].openCount)
        assertEquals(listOf("item-s1", "item-s2", "item-s3"), titles(blocks[0]))
    }

    @Test
    fun `each chosen list has its own item count`() {
        val state = state(
            (1..5).map { item("s$it", shopping, created = it.toLong()) } +
                (1..5).map { item("e$it", errands, created = it.toLong()) },
        )
        val blocks = ListsCardLines.select(state, choice(shopping.id to 1, errands.id to 5))

        assertEquals(listOf(shopping.id, errands.id), blocks.map { it.listId })
        assertEquals(listOf("item-s1"), titles(blocks[0]))
        assertEquals(listOf("item-e1", "item-e2", "item-e3", "item-e4", "item-e5"), titles(blocks[1]))
    }

    @Test
    fun `list order is the chosen order and item order matches the list screen`() {
        val state = state(
            listOf(
                item("s-late", shopping, created = 90),
                item("s-early", shopping, created = 10),
                item("g-late", garden, created = 80),
                item("g-early", garden, created = 20),
            ),
        )
        val blocks = ListsCardLines.select(state, choice(garden.id to 2, shopping.id to 2))

        assertEquals(listOf(garden.id, shopping.id), blocks.map { it.listId })
        assertEquals(listOf("item-g-early", "item-g-late"), titles(blocks[0]))
        assertEquals(listOf("item-s-early", "item-s-late"), titles(blocks[1]))
    }

    @Test
    fun `at most three lists and five items survive decoding and selection`() {
        val raw = TodayListsChoice.encode(
            choice(shopping.id to 99, errands.id to 0, garden.id to 4, packing.id to 2),
        )
        val decoded = TodayListsChoice.decode(raw)

        assertEquals(3, decoded.entries.size)
        assertEquals(listOf(shopping.id, errands.id, garden.id), decoded.entries.map { it.listId })
        assertEquals(listOf(5, 1, 4), decoded.entries.map { it.count })

        val state = state((1..7).map { item("s$it", shopping, created = it.toLong()) })
        val block = ListsCardLines.select(state, decoded).single()
        assertEquals(5, block.items.size)
        assertEquals(7, block.openCount)
    }

    @Test
    fun `done and deleted items never appear or count as open`() {
        val state = state(
            listOf(
                item("open", shopping, created = 1),
                item("done", shopping, doneAt = 20, created = 2),
                item("gone", shopping, deleted = true, created = 3),
            ),
        )
        val block = ListsCardLines.select(state, choice(shopping.id to 5)).single()

        assertEquals(1, block.openCount)
        assertEquals(listOf("item-open"), titles(block))
    }

    @Test
    fun `a chosen list with no open items is hidden`() {
        val state = state(
            listOf(item("done-g", garden, doneAt = 2)) +
                (1..2).map { item("s$it", shopping, created = it.toLong()) },
        )
        val blocks = ListsCardLines.select(state, choice(garden.id to 3, shopping.id to 2))

        assertEquals(listOf(shopping.id), blocks.map { it.listId })
        assertEquals(listOf("item-s1", "item-s2"), titles(blocks[0]))
    }

    @Test
    fun `a deleted chosen list is skipped and the other choices stay`() {
        val deletedGarden = garden.copy(deleted = true)
        val lists = all.map { if (it.id == garden.id) deletedGarden else it }
        val state = state(
            listOf(item("g1", deletedGarden), item("s1", shopping)),
            lists = lists,
        )
        val blocks = ListsCardLines.select(state, choice(garden.id to 2, shopping.id to 2))

        assertEquals(listOf(shopping.id), blocks.map { it.listId })
        assertEquals(emptyList<ListsCardLines.ChosenList>(), ListsCardLines.effectiveLists(state, choice(garden.id to 2)).filter { it.listId == garden.id })
    }

    @Test
    fun `when every chosen list is gone the default applies without rewriting the pref`() {
        val deletedErrands = errands.copy(deleted = true)
        val lists = all.map { if (it.id == errands.id) deletedErrands else it }
        val state = state(
            listOf(item("gone", deletedErrands), item("s1", shopping)),
            lists = lists,
        )
        val stored = TodayListsChoice.encode(choice(errands.id to 1))

        val blocks = ListsCardLines.select(state, TodayListsChoice.decode(stored))

        assertEquals(shopping.id, blocks.single().listId)
        // The fallback is resolved from state only: the stored text is untouched.
        assertTrue(stored.contains(errands.id))
        assertFalse(stored.contains(shopping.id))
        assertEquals(stored, TodayListsChoice.encode(TodayListsChoice.decode(stored)))
    }

    @Test
    fun `malformed or partial stored text falls back to the default`() {
        val bad = listOf(
            "",
            "   ",
            "not json",
            "{}",
            "{\"other\":[]}",
            "{\"lists\":[]}",
            "{\"lists\":\"shopping\"}",
            "{\"lists\":[{\"id\":\"l-shopping\"}]}",
            "{\"lists\":[{\"count\":3}]}",
            "{\"lists\":[{\"id\":\"l-shopping\",\"count\":\"3\"}]}",
            "{\"lists\":[{\"id\":\"l-shopping\",\"count\":3,\"extra\":1}]}",
        )
        val state = state(listOf(item("s1", shopping, created = 1)))
        for (raw in bad) {
            assertEquals("default choice for '$raw'", TodayListsChoice.default(), TodayListsChoice.decode(raw))
            assertEquals(shopping.id, ListsCardLines.select(state, TodayListsChoice.decode(raw)).single().listId)
        }
    }

    @Test
    fun `round trip keeps distinct non-default values and order`() {
        val original = choice(errands.id to 5, shopping.id to 1, packing.id to 3)
        val encoded = TodayListsChoice.encode(original)

        assertEquals(original, TodayListsChoice.decode(encoded))
        assertEquals("", TodayListsChoice.encode(TodayListsChoice.default()))
        assertEquals(TodayListsChoice.default(), TodayListsChoice.decode(""))
    }

    @Test
    fun `duplicate ids are removed with the first count kept`() {
        val decoded = TodayListsChoice.decode(
            "{\"lists\":[{\"id\":\"l-shopping\",\"count\":1},{\"id\":\"l-shopping\",\"count\":5},{\"id\":\"l-errands\",\"count\":2}]}",
        )
        assertEquals(choice(shopping.id to 1, errands.id to 2), decoded)
    }

    @Test
    fun `ticking the first item brings the next one up and undo restores it`() {
        var current = state((1..3).map { item("s$it", shopping, created = it.toLong()) })
        fun items() = ListsCardLines.select(current, choice(shopping.id to 2)).single().items.map { it.id }

        assertEquals(listOf("s1", "s2"), items())
        current = Lists.markDoneOnce(current, "s1", 100L)
        assertEquals(listOf("s2", "s3"), items())
        current = Lists.markDoneOnce(current, "s2", 110L)
        assertEquals(listOf("s3"), items())
        current = Lists.undoDoneOnce(current, "s2", 120L)
        assertEquals(listOf("s2", "s3"), items())
    }

    @Test
    fun `a reusable checklist can be chosen and ticked like any other list`() {
        val state = state(
            listOf(item("p2", packing, created = 2), item("p1", packing, created = 1)),
        )
        val blocks = ListsCardLines.select(state, choice(packing.id to 1))

        assertEquals(packing.id, blocks.single().listId)
        assertEquals(listOf("item-p1"), titles(blocks.single()))
        val ticked = Lists.markDoneOnce(state, "p1", 200L)
        assertEquals(listOf("item-p2"), titles(ListsCardLines.select(ticked, choice(packing.id to 1)).single()))
    }

    @Test
    fun `a second tick inside the cooldown is refused`() {
        val gate = ListsCardTickGate()
        val cooldown = ListsCardTickGate.COOLDOWN_MS
        assertTrue(gate.tryTick(37L))
        assertFalse(gate.tryTick(37L + cooldown - 1))
        assertTrue(gate.tryTick(37L + cooldown))
        assertFalse(gate.tryTick(38L + cooldown))
    }

    @Test
    fun `no lists means nothing to show`() {
        assertEquals(emptyList<ListsCardLines.Block>(), ListsCardLines.select(state(emptyList(), lists = emptyList()), TodayListsChoice.default()))
    }
}
