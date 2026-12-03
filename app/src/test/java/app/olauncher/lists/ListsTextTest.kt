package app.olauncher.lists

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListsTextTest {
    private val noon = ZonedDateTime.of(2025, 10, 22, 12, 0, 0, 0, ZoneId.of("Europe/Berlin"))

    @Test
    fun `note command reads a trailing date token`() {
        assertEquals(ListsText.Parsed.Ok("pay rent", LocalDate.of(2025, 11, 1)), ListsText.parse("pay rent 1.11", noon))
        assertEquals(ListsText.Parsed.Ok("return book", LocalDate.of(2025, 10, 24)), ListsText.parse("return book fri", noon))
        assertEquals(ListsText.Parsed.Ok("call", LocalDate.of(2025, 10, 23)), ListsText.parse("call tomorrow", noon))
        assertEquals(ListsText.Parsed.Ok("a", LocalDate.of(2026, 1, 5)), ListsText.parse("a 5.1", noon))
    }

    @Test
    fun `note command leaves undated text alone and cleans whitespace`() {
        assertEquals(ListsText.Parsed.Ok("buy milk", null), ListsText.parse("  buy   milk ", noon))
        assertEquals(ListsText.Parsed.Ok("pay 5", null), ListsText.parse("pay 5", noon))
        assertEquals(ListsText.Parsed.Ok("fri", null), ListsText.parse("fri", noon))
        assertEquals(ListsText.Parsed.Ok("fri meeting", null), ListsText.parse("fri meeting", noon))
        assertEquals(ListsText.Parsed.Ok("", null), ListsText.parse("  ", noon))
        assertEquals(ListsText.MAX_TEXT_CHARS, ListsText.clean("a".repeat(500)).length)
    }

    @Test
    fun `note command reports an unreadable date`() {
        assertEquals(ListsText.Parsed.Error("32.13"), ListsText.parse("pay rent 32.13", noon))
        assertEquals(ListsText.Parsed.Error("31.2"), ListsText.parse("x 31.2", noon))
    }

    @Test
    fun `checklist capture splits a title and item texts`() {
        assertEquals("Shopping" to listOf("milk", "eggs"), ListsText.parseChecklist("[] Shopping: milk, eggs"))
        assertEquals("" to listOf("milk", "eggs"), ListsText.parseChecklist("[] milk, eggs"))
        assertEquals("Meet at 10:30" to listOf("Anna"), ListsText.parseChecklist("[] Meet at 10:30: Anna"))
        assertNull(ListsText.parseChecklist("[] "))
        assertNull(ListsText.parseChecklist("milk, eggs"))
    }

    @Test
    fun `due day label uses the short English format`() {
        assertEquals("Fri 24 Oct", ListsText.dateLabel(LocalDate.of(2025, 10, 24)))
    }
}
