package app.olauncher.lists

import app.olauncher.data.store.VikunjaProject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Detection is one Context-free rule shared by sync, rows, Start over and overview. */
class ChecklistDetectionTest {

    private fun list(
        id: String,
        title: String,
        serverId: Long? = null,
        parent: Long? = null,
        isInbox: Boolean = false,
        deleted: Boolean = false,
        position: Int = 0,
    ) = TodoList(
        id = id,
        title = title,
        serverId = serverId,
        parentServerId = parent,
        isInbox = isInbox,
        deleted = deleted,
        position = position,
    )

    private fun state(vararg lists: TodoList) = ListsState(lists = lists.toList())

    @Test(timeout = 2000)
    fun `nested descendants count but the Checklists list Inbox and deleted lists do not`() {
        val inbox = list("l-inbox", "Inbox", 101, isInbox = true)
        val home = list("l-home", "Home", 102)
        val checklists = list("l-checklists", "  ChEcKlIsTs \n", 103, 102)
        val packing = list("l-packing", "Packing", 104, 103)
        val snacks = list("l-snacks", "Snacks", 105, 104)
        val inboxChild = list("l-inbox-child", "Inbox child", 106, 103, isInbox = true)
        val deletedParent = list("l-deleted", "CHECKLISTS", 107, 102, deleted = true)
        val orphan = list("l-orphan", "Orphan", 108, 107)
        val current = state(inbox, home, checklists, packing, snacks, inboxChild, deletedParent, orphan)

        assertTrue(Lists.isChecklist(current, packing.id))
        assertTrue(Lists.isChecklist(current, snacks.id))
        assertFalse(Lists.isChecklist(current, checklists.id))
        assertFalse(Lists.isChecklist(current, home.id))
        assertFalse(Lists.isChecklist(current, inbox.id))
        assertFalse(Lists.isChecklist(current, inboxChild.id))
        assertFalse("a deleted ancestor does not count", Lists.isChecklist(current, orphan.id))
        assertFalse(Lists.isChecklist(current, deletedParent.id))
        assertFalse(Lists.isChecklist(current, "l-missing"))
    }

    @Test
    fun `the ancestor title is trimmed and case-insensitive but must be exact`() {
        val upper = list("l-upper", "\tCHECKLISTS  ", 201)
        val mixed = list("l-mixed", "CheckLists", 202, 201)
        val named = list("l-named", "My Checklists", 203)
        val spaced = list("l-spaced", "Check lists", 204, 203)
        val current = state(upper, mixed, named, spaced)

        assertTrue(Lists.isChecklist(current, mixed.id))
        assertFalse(Lists.isChecklist(current, named.id))
        assertFalse(Lists.isChecklist(current, spaced.id))
        assertFalse(Lists.isChecklist(current, upper.id))
    }

    @Test(timeout = 2000)
    fun `a parent cycle terminates and the Checklists node itself is still not a checklist`() {
        val first = list("l-a", " Checklists ", 301, 303)
        val second = list("l-b", "B", 302, 301)
        val third = list("l-c", "C", 303, 302)
        val current = state(first, second, third)

        assertFalse(Lists.isChecklist(current, first.id))
        assertTrue(Lists.isChecklist(current, second.id))
        assertTrue(Lists.isChecklist(current, third.id))
    }

    @Test
    fun `checklist project ids come from the fetched tree in ascending order`() {
        fun project(id: Long, title: String, parent: Long? = null) = VikunjaProject(
            id = id,
            title = title,
            hexColor = "",
            ownerName = "",
            position = 0,
            isArchived = false,
            parentProjectId = parent,
        )
        val projects = listOf(
            project(15, "Leaving", 11),
            project(11, " Checklists "),
            project(12, "Packing", 11),
            project(14, "Errands", 9),
            project(13, "Snacks", 12),
            project(0, "Checklists", 11),
            project(9, "Home"),
        )
        assertEquals(listOf(12L, 13L, 15L), Lists.checklistProjectIds(projects))
        assertTrue(Lists.checklistProjectIds(listOf(project(11, "Checklists"), project(9, "Home"))).isEmpty())
    }
}
