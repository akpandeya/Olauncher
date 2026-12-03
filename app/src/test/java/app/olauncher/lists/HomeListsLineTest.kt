package app.olauncher.lists

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class HomeListsLineTest {

    private val inbox = TodoList(id = "l-inbox", title = "Inbox", isInbox = true)
    private val shopping = TodoList(id = "l-shopping", title = "Shopping", position = 1)
    private val errands = TodoList(id = "l-errands", title = "Errands", position = 2)
    private val lists = listOf(inbox, shopping, errands)

    private fun item(
        id: String,
        listId: String,
        done: Boolean = false,
        deleted: Boolean = false,
    ) = TodoItem(
        id = id,
        listId = listId,
        title = id,
        done = done,
        deleted = deleted,
        created = id.hashCode().toLong(),
        updated = 0L,
    )

    private fun text(line: HomeListsLine.Line): String = line.text(
        withCount = { title, count -> "→ $title $count" },
        plain = { title -> "→ $title" },
    )

    private fun spoken(line: HomeListsLine.Line): String = line.spoken(
        withCount = { title, count -> "$title, $count open items" },
        noOpen = { title -> "$title, no open items" },
    )

    private fun assertUniqueLabels(choices: List<HomeListsLine.Choice>) {
        val seen = HashSet<String>()
        choices.forEach { choice ->
            assertTrue("duplicate label: ${choice.label}", seen.add(choice.label.lowercase(Locale.ROOT)))
            assertFalse("list id shown: ${choice.label}", choice.label.contains(choice.listId))
        }
    }

    @Test
    fun `a one-shot launch gate ignores a fast second tap until Home is back`() {
        val gate = HomeListsLineLaunchGate()
        assertTrue(gate.tryLaunch())
        assertFalse(gate.tryLaunch())
        assertFalse(gate.tryLaunch())
        gate.reset()
        assertTrue(gate.tryLaunch())
    }

    @Test
    fun `a chosen list other than Shopping wins with its own open count`() {
        val state = ListsState(
            lists = lists,
            items = listOf(
                item("s1", shopping.id),
                item("s2", shopping.id),
                item("s3", shopping.id),
                item("e1", errands.id),
                item("e2", errands.id),
            ),
        )
        val line = HomeListsLine.select(state, errands.id, "Lists")
        assertEquals(errands.id, line.listId)
        assertEquals("Errands", line.title)
        assertEquals(2, line.openCount)
        assertEquals("→ Errands 2", text(line))
        assertEquals("Errands, 2 open items", spoken(line))
    }

    @Test
    fun `no stored choice falls back to Shopping without touching the state`() {
        val state = ListsState(lists = lists, items = listOf(item("s1", shopping.id)))
        val line = HomeListsLine.select(state, "", "Lists")
        assertEquals(shopping.id, line.listId)
        assertEquals("Shopping", line.title)
        assertEquals("→ Shopping 1", text(line))
        assertEquals(lists, state.lists)
    }

    @Test
    fun `an unknown id falls back to Shopping`() {
        val state = ListsState(lists = lists, items = listOf(item("s1", shopping.id)))
        val line = HomeListsLine.select(state, "l-gone-after-sync", "Lists")
        assertEquals(shopping.id, line.listId)
        assertEquals("Shopping", line.title)
    }

    @Test
    fun `a deleted stored choice falls back to Shopping but remains in the stored state`() {
        val deleted = errands.copy(deleted = true)
        val state = ListsState(
            lists = listOf(inbox, shopping, deleted),
            items = listOf(item("e1", deleted.id), item("s1", shopping.id)),
        )
        val line = HomeListsLine.select(state, deleted.id, "Lists")
        assertEquals(shopping.id, line.listId)
        assertEquals("→ Shopping 1", text(line))
        assertTrue(state.lists.any { it.id == deleted.id && it.deleted })
    }

    @Test
    fun `no Shopping list means the line opens the Lists screen`() {
        val state = ListsState(
            lists = listOf(inbox, errands),
            items = listOf(item("e1", errands.id)),
        )
        val line = HomeListsLine.select(state, "l-unknown", "Lists")
        assertNull(line.listId)
        assertEquals("Lists", line.title)
        assertEquals(0, line.openCount)
        assertEquals("→ Lists", text(line))
        assertEquals("Lists", spoken(line))
    }

    @Test
    fun `a deleted Shopping list is not a fallback`() {
        val state = ListsState(lists = listOf(inbox, shopping.copy(deleted = true)))
        assertEquals("→ Lists", text(HomeListsLine.select(state, "", "Lists")))
    }

    @Test
    fun `zero open items leaves the count off the line`() {
        val state = ListsState(lists = lists)
        val line = HomeListsLine.select(state, shopping.id, "Lists")
        assertEquals("→ Shopping", text(line))
        assertEquals("Shopping, no open items", spoken(line))
    }

    @Test
    fun `done and deleted items are not counted`() {
        val state = ListsState(
            lists = lists,
            items = listOf(
                item("open", shopping.id),
                item("done", shopping.id, done = true),
                item("deleted", shopping.id, deleted = true),
                item("done-deleted", shopping.id, done = true, deleted = true),
                item("inbox-open", inbox.id),
            ),
        )
        assertEquals(1, HomeListsLine.select(state, shopping.id, "Lists").openCount)
    }

    @Test
    fun `a sub-list with open items does not add to the chosen list count`() {
        val sublist = TodoList(
            id = "l-sub",
            title = "Shopping extras",
            serverId = 70L,
            parentServerId = 60L,
        )
        val parent = shopping.copy(serverId = 60L)
        val state = ListsState(
            lists = listOf(inbox, parent, sublist),
            items = listOf(
                item("s1", parent.id),
                item("s2", parent.id, done = true),
                item("sub1", sublist.id),
                item("sub2", sublist.id),
            ),
        )
        val line = HomeListsLine.select(state, parent.id, "Lists")
        assertEquals(shopping.id, line.listId)
        assertEquals(1, line.openCount)
        assertEquals("→ Shopping 1", text(line))
    }

    @Test
    fun `choices use Lists screen order and label sub-lists with their parent`() {
        val work = TodoList(id = "l-work", title = "Work", position = 2, serverId = 100L)
        val personal = TodoList(id = "l-personal", title = "Personal", position = 3, serverId = 200L)
        val workErrand = TodoList(id = "l-work-errand", title = "Errands", parentServerId = 100L)
        val personalErrand = TodoList(id = "l-personal-errand", title = "Errands", parentServerId = 200L)
        val checklists = TodoList(id = "l-checklists", title = "Checklists", position = 4, serverId = 300L)
        val holiday = TodoList(id = "l-holiday", title = "Holiday", parentServerId = 300L)
        val state = ListsState(
            lists = listOf(inbox, shopping, work, personal, checklists, workErrand, personalErrand, holiday),
            items = listOf(
                item("i", inbox.id),
                item("s", shopping.id),
                item("w", work.id),
                item("p", personal.id),
                item("we", workErrand.id),
                item("pe", personalErrand.id),
                item("h", holiday.id),
            ),
        )
        val choices = HomeListsLine.choices(state)
        assertEquals(
            listOf(inbox.id, shopping.id, work.id, workErrand.id, personal.id, personalErrand.id, holiday.id),
            choices.map { it.listId },
        )
        assertEquals(listOf("Inbox", "Shopping", "Work", "Work › Errands", "Personal", "Personal › Errands", "Checklists › Holiday"),
            choices.map { it.label })
        assertFalse("heading-only container is not pickable", choices.any { it.listId == checklists.id })
    }

    @Test
    fun `a unique title keeps its plain name in the picker`() {
        val state = ListsState(lists = lists)
        assertEquals(
            listOf("Inbox", "Shopping", "Errands"),
            HomeListsLine.choices(state).map { it.label },
        )
    }

    @Test
    fun `a sub-list shows its immediate parent even when its title is unique`() {
        val shoppingParent = shopping.copy(serverId = 60L)
        val india = TodoList(id = "l-india", title = "India", parentServerId = 60L)
        val checklists = TodoList(id = "l-checklists", title = "Checklists", serverId = 300L)
        val holiday = TodoList(id = "l-holiday", title = "Holiday", parentServerId = 300L)
        val state = ListsState(
            lists = listOf(inbox, shoppingParent, india, checklists, holiday),
            items = listOf(item("s", shoppingParent.id), item("i", india.id), item("h", holiday.id)),
        )
        val choices = HomeListsLine.choices(state)
        assertEquals("Shopping › India", choices.first { it.listId == india.id }.label)
        assertEquals("Checklists › Holiday", choices.first { it.listId == holiday.id }.label)
        assertFalse("heading-only container is not pickable", choices.any { it.listId == checklists.id })
        assertUniqueLabels(choices)
    }

    @Test
    fun `equal parent labels grow by one ancestor until they differ`() {
        val home = TodoList(id = "l-home", title = "Home", serverId = 1L)
        val office = TodoList(id = "l-office", title = "Office", serverId = 2L)
        val homeWork = TodoList(id = "l-home-work", title = "Work", serverId = 10L, parentServerId = 1L)
        val officeWork = TodoList(id = "l-office-work", title = "Work", serverId = 20L, parentServerId = 2L)
        val homeErrand = TodoList(id = "l-home-errand", title = "Errands", parentServerId = 10L)
        val officeErrand = TodoList(id = "l-office-errand", title = "Errands", parentServerId = 20L)
        val state = ListsState(
            lists = listOf(inbox, home, office, homeWork, officeWork, homeErrand, officeErrand),
            items = listOf(item("he", homeErrand.id), item("oe", officeErrand.id)),
        )
        val choices = HomeListsLine.choices(state)
        assertEquals("Home › Work › Errands", choices.first { it.listId == homeErrand.id }.label)
        assertEquals("Office › Work › Errands", choices.first { it.listId == officeErrand.id }.label)
        assertUniqueLabels(choices)
    }

    @Test
    fun `identical full paths are numbered in picker order without ids`() {
        val checklists = TodoList(id = "l-checklists", title = "Checklists", serverId = 300L)
        val first = TodoList(id = "l-first", title = "Holiday", parentServerId = 300L, position = 1)
        val second = TodoList(id = "l-second", title = "Holiday", parentServerId = 300L, position = 2)
        val state = ListsState(
            lists = listOf(inbox, checklists, first, second),
            items = listOf(item("1", first.id), item("2", second.id)),
        )
        val choices = HomeListsLine.choices(state)
        assertEquals(listOf(inbox.id, first.id, second.id), choices.map { it.listId })
        assertEquals(
            listOf("Inbox", "Checklists › Holiday (1)", "Checklists › Holiday (2)"),
            choices.map { it.label },
        )
        assertUniqueLabels(choices)
    }

    @Test
    fun `numbers skip labels already used by a numbered title`() {
        val first = TodoList(id = "l-a1", title = "A", position = 1)
        val second = TodoList(id = "l-a2", title = "A", position = 2)
        val numbered = TodoList(id = "l-a3", title = "A (1)", position = 3)
        val choices = HomeListsLine.choices(ListsState(lists = listOf(first, second, numbered)))
        assertEquals(listOf("A (2)", "A (3)", "A (1)"), choices.map { it.label })
        assertUniqueLabels(choices)
    }

    @Test
    fun `a title that looks like a path stays unique in the picker`() {
        val work = TodoList(id = "l-work", title = "Work", position = 1, serverId = 100L)
        val child = TodoList(id = "l-child", title = "Errands", parentServerId = 100L)
        val pathTitle = TodoList(id = "l-path", title = "Work › Errands", position = 2)
        val state = ListsState(
            lists = listOf(work, child, pathTitle),
            items = listOf(item("w", work.id), item("c", child.id)),
        )
        val choices = HomeListsLine.choices(state)
        assertEquals(
            listOf("Work", "Work › Errands (1)", "Work › Errands (2)"),
            choices.map { it.label },
        )
        assertUniqueLabels(choices)
    }

    @Test
    fun `labels are unique ignoring case`() {
        val upper = TodoList(id = "l-upper", title = "Shopping", position = 1)
        val lower = TodoList(id = "l-lower", title = "shopping", position = 2)
        val choices = HomeListsLine.choices(ListsState(lists = listOf(upper, lower)))
        assertEquals(listOf("Shopping (1)", "Shopping (2)"), choices.map { it.label })
        assertUniqueLabels(choices)
    }

    @Test
    fun `a missing or deleted parent leaves the child pickable under its plain title`() {
        val deletedParent = TodoList(id = "l-gone-parent", title = "Gone", serverId = 900L, deleted = true)
        val orphan = TodoList(id = "l-orphan", title = "India", parentServerId = 900L)
        val unknown = TodoList(id = "l-unknown-parent", title = "India", parentServerId = 901L)
        val state = ListsState(
            lists = listOf(deletedParent, orphan, unknown),
            items = listOf(item("o", orphan.id), item("u", unknown.id)),
        )
        val choices = HomeListsLine.choices(state)
        assertEquals(listOf(orphan.id, unknown.id), choices.map { it.listId })
        assertEquals(listOf("India (1)", "India (2)"), choices.map { it.label })
        assertUniqueLabels(choices)
    }

    @Test
    fun `the settings value uses the picker label while the home line keeps the plain title`() {
        val work = TodoList(id = "l-work", title = "Work", position = 1, serverId = 100L)
        val first = TodoList(id = "l-first", title = "India", parentServerId = 100L)
        val second = TodoList(id = "l-second", title = "India", parentServerId = 100L)
        val state = ListsState(
            lists = listOf(work, first, second),
            items = listOf(item("w", work.id), item("1", first.id), item("2", second.id)),
        )
        val line = HomeListsLine.select(state, second.id, "Lists")
        assertEquals("India", line.title)
        assertEquals("→ India 1", text(line))
        val pickerLabel = HomeListsLine.choices(state).first { it.listId == second.id }.label
        assertEquals("Work › India (2)", pickerLabel)
        assertEquals(pickerLabel, HomeListsLine.label(state, line))
    }

    @Test
    fun `the settings value falls back to the plain title when no list is effective`() {
        assertEquals(
            "Lists",
            HomeListsLine.label(ListsState(), HomeListsLine.select(ListsState(), "", "Lists")),
        )
        val container = TodoList(id = "l-container", title = "Checklists", serverId = 300L)
        val child = TodoList(id = "l-child", title = "India", parentServerId = 300L)
        val state = ListsState(lists = listOf(container, child), items = listOf(item("c", child.id)))
        assertEquals("Checklists", HomeListsLine.label(state, HomeListsLine.select(state, container.id, "Lists")))
    }

    @Test
    fun `no lists yields no picker choices`() {
        assertTrue(HomeListsLine.choices(ListsState()).isEmpty())
    }
}
