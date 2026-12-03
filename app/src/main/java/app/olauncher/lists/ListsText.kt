package app.olauncher.lists

import app.olauncher.helper.EventCommand
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Text rules shared by Lists capture and the drawer commands that feed it.
 * Context-free so the `:n` grammar and due-day labels stay unit testable.
 */
object ListsText {
    private const val CHECKLIST_PREFIX = "[]"
    const val MAX_TEXT_CHARS = 200
    const val MAX_ITEMS = 20
    private val WHITESPACE = Regex("""\s+""")
    private val DATE_LABEL = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

    sealed class Parsed {
        /** [text] is cleaned capture text; [showFrom] is the trailing date token, if any. */
        data class Ok(val text: String, val showFrom: LocalDate?) : Parsed()

        /** [token] is the unreadable date text. */
        data class Error(val token: String) : Parsed()
    }

    /**
     * Splits `:n` args into text and an optional trailing date token (same grammar as `:e`).
     * The first word is always text. A date-shaped token that is not a real date is an error.
     */
    fun parse(args: String, now: ZonedDateTime): Parsed {
        val words = args.trim().split(WHITESPACE).filter { it.isNotEmpty() }
        val last = words.lastOrNull()
        if (words.size < 2 || last == null || !EventCommand.looksLikeDate(last)) return Parsed.Ok(clean(args), null)
        val date = EventCommand.parseDate(last, now.toLocalDate()) ?: return Parsed.Error(last)
        return Parsed.Ok(clean(words.dropLast(1).joinToString(" ")), date)
    }

    /** `Fri 24 Oct` for a due day. */
    fun dateLabel(date: LocalDate): String = date.format(DATE_LABEL)

    /**
     * Reads `[] Shopping: milk, eggs` as a title and item texts (`[] milk, eggs` has no title).
     * The title ends at the first `:` that is followed by a space or the end (so `10:30` is not
     * one), only if that comes before the first `,`. Null when there is no item.
     */
    internal fun parseChecklist(cleaned: String): Pair<String, List<String>>? {
        if (!cleaned.startsWith(CHECKLIST_PREFIX)) return null
        var rest = cleaned.removePrefix(CHECKLIST_PREFIX).trim()
        var title = ""
        val colon = Regex(":(\\s|$)").find(rest)?.range?.first ?: -1
        val comma = rest.indexOf(',')
        if (colon >= 0 && (comma < 0 || colon < comma)) {
            title = rest.substring(0, colon).trim()
            rest = rest.substring(colon + 1)
        }
        val items = rest.split(',').map { it.trim() }.filter { it.isNotEmpty() }.take(MAX_ITEMS)
        if (items.isEmpty()) return null
        return title to items
    }

    /** One-line capture text: whitespace collapsed, cut to [MAX_TEXT_CHARS]. Empty if blank. */
    fun clean(text: String): String = text.trim().replace(WHITESPACE, " ").take(MAX_TEXT_CHARS).trim()
}
