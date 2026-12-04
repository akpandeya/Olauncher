package app.olauncher.lists

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure editor operations: each returns a new choice and leaves the original alone. */
class TodayListsChoiceTest {

    private fun choice(vararg pairs: Pair<String, Int>) =
        TodayListsChoice.of(pairs.map { TodayListsChoice.entry(it.first, it.second) })

    private fun pairs(choice: TodayListsChoice) = choice.entries.map { it.listId to it.count }

    @Test
    fun `three lists become two then one by removal, keeping order and counts`() {
        val start = choice("list-alpha" to 1, "list-bravo" to 5, "list-charlie" to 2)

        val two = start.remove("list-bravo")
        assertEquals(
            listOf("list-alpha" to 1, "list-charlie" to 2),
            pairs(two),
        )
        val one = two.remove("list-charlie")
        assertEquals(listOf("list-alpha" to 1), pairs(one))

        assertEquals(
            listOf("list-alpha" to 1, "list-bravo" to 5, "list-charlie" to 2),
            pairs(start),
        )
    }

    @Test
    fun `removing the only entry does nothing so the fallback is never persisted`() {
        val only = choice("list-solo" to 4)
        assertEquals(only, only.remove("list-solo"))
        assertEquals(listOf("list-solo" to 4), pairs(only.remove("list-solo")))
        assertEquals(TodayListsChoice.encode(only), TodayListsChoice.encode(only.remove("list-solo")))

        val empty = TodayListsChoice.default()
        assertEquals(empty, empty.remove("list-alpha"))
        assertEquals("", TodayListsChoice.encode(empty.remove("")))
    }

    @Test
    fun `a fourth list is not added and neither is a blank or duplicate id`() {
        val full = choice("list-alpha" to 1, "list-bravo" to 2, "list-charlie" to 4)
        assertEquals(full, full.add("list-delta"))
        assertEquals(full, full.add("list-alpha"))
        assertEquals(full, full.add(" "))

        val two = choice("list-alpha" to 1, "list-bravo" to 5)
        assertEquals(
            listOf("list-alpha" to 1, "list-bravo" to 5, "list-delta" to TodayListsChoice.DEFAULT_COUNT),
            pairs(two.add("list-delta")),
        )
        assertEquals(two, two.add("list-missing").remove("list-missing"))
    }

    @Test
    fun `replace keeps position and count only for a new unchosen id`() {
        val start = choice("list-alpha" to 1, "list-bravo" to 5, "list-charlie" to 2)

        assertEquals(
            listOf("list-alpha" to 1, "list-delta" to 5, "list-charlie" to 2),
            pairs(start.replace("list-bravo", "list-delta")),
        )
        assertEquals(start, start.replace("list-missing", "list-delta"))
        assertEquals(start, start.replace("list-bravo", "list-charlie"))
        assertEquals(start, start.replace("list-bravo", " "))
        assertEquals(start, start.replace("list-bravo", "list-bravo"))
    }

    @Test
    fun `set count clamps out of range values and ignores absent ids`() {
        val start = choice("list-alpha" to 1, "list-bravo" to 2)

        assertEquals(
            listOf("list-alpha" to 1, "list-bravo" to TodayListsChoice.MIN_COUNT),
            pairs(start.setCount("list-bravo", 0)),
        )
        assertEquals(
            listOf("list-alpha" to TodayListsChoice.MAX_COUNT, "list-bravo" to 2),
            pairs(start.setCount("list-alpha", 9)),
        )
        assertEquals(start, start.setCount("list-missing", 4))
        assertEquals(start, start.setCount("", 4))
    }

    @Test
    fun `encode and decode round trip after edits`() {
        val edited = choice("list-alpha" to 1, "list-bravo" to 5)
            .add("list-charlie")
            .setCount("list-charlie", 9)
            .replace("list-alpha", "list-delta")
            .remove("list-bravo")

        assertEquals(listOf("list-delta" to 1, "list-charlie" to 5), pairs(edited))
        val raw = TodayListsChoice.encode(edited)
        assertEquals(edited, TodayListsChoice.decode(raw))
        assertEquals(pairs(edited), pairs(TodayListsChoice.decode(raw)))
    }
}
