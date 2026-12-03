package app.olauncher.lists

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checklist lines carry whole-list done/total counts without changing the layout rules. */
class ChecklistOverviewCountsTest {

    private fun list(
        id: String,
        title: String,
        serverId: Long,
        parent: Long? = null,
        position: Int = 0,
    ) = TodoList(id = id, title = title, serverId = serverId, parentServerId = parent, position = position)

    private fun item(id: String, listId: String, created: Long, done: Boolean) = TodoItem(
        id = id,
        listId = listId,
        title = "$id title",
        created = created,
        updated = created,
        done = done,
        doneAt = if (done) 1000L + created else null,
    )

    @Test
    fun `a checklist card and its checklist subline show ticked slash total while other lines keep open counts`() {
        val parent = list("l-parent", "  cHeCkLiStS ", 101, null, 1)
        val packing = list("l-packing", "Packing", 102, 101, 2)
        val snacks = list("l-snacks", "Snacks", 103, 102, 3)
        val errands = list("l-errands", "Errands", 104, position = 4)
        val current = ListsState(
            lists = listOf(parent, packing, snacks, errands),
            items = listOf(
                item("i-p1", packing.id, 10L, done = true),
                item("i-p2", packing.id, 20L, done = false),
                item("i-p3", packing.id, 30L, done = true),
                item("i-p4", packing.id, 40L, done = true),
                item("i-p5", packing.id, 50L, done = false),
                item("i-s1", snacks.id, 60L, done = false),
                item("i-s2", snacks.id, 70L, done = true),
                item("i-e1", errands.id, 80L, done = false),
                item("i-e2", errands.id, 90L, done = false),
                item("i-e3", errands.id, 100L, done = false),
                item("i-e4", errands.id, 110L, done = true),
            ),
        )

        val rows = ListsOverviewPlanner.rows(current)
        assertEquals(
            listOf("Errands", "  cHeCkLiStS ", "Packing", "Snacks"),
            rows.mapNotNull { row ->
                when (row) {
                    is OverviewRow.Heading -> row.path.split(ListsOverviewPlanner.PATH_SEPARATOR).last()
                    is OverviewRow.ListLine -> row.list.title
                    else -> null
                }
            },
        )

        val card = rows.single { it is OverviewRow.ListLine.Card && it.list.id == packing.id } as OverviewRow.ListLine
        assertTrue(card.isChecklist)
        assertEquals(3, card.doneCount)
        assertEquals(5, card.totalCount)
        assertEquals(2, card.openCount)

        val sub = rows.single { it is OverviewRow.ListLine.Sublist && it.list.id == snacks.id } as OverviewRow.ListLine
        assertTrue(sub.isChecklist)
        assertEquals(1, sub.doneCount)
        assertEquals(2, sub.totalCount)
        assertEquals(1, sub.openCount)

        val plain = rows.single { it is OverviewRow.ListLine.Card && it.list.id == errands.id } as OverviewRow.ListLine
        assertFalse(plain.isChecklist)
        assertEquals(0, plain.doneCount)
        assertEquals(0, plain.totalCount)
        assertEquals(3, plain.openCount)
    }

    @Test
    fun `the Checklists container itself is not marked as a checklist`() {
        val parent = list("l-parent", "Checklists", 201)
        val packing = list("l-packing", "Packing", 202, 201)
        val current = ListsState(
            lists = listOf(parent, packing),
            items = listOf(item("i-p", packing.id, 10L, done = true)),
        )
        val line = ListsOverviewPlanner.rows(current)
            .single { it is OverviewRow.ListLine && it.list.id == packing.id } as OverviewRow.ListLine
        assertTrue(line.isChecklist)
        assertEquals(1, line.doneCount)
        assertEquals(1, line.totalCount)
        assertFalse(Lists.isChecklist(current, parent.id))
    }
}
