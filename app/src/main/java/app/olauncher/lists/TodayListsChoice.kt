package app.olauncher.lists

import org.json.JSONArray
import org.json.JSONObject

/**
 * The ordered choice behind the Today Lists card: up to [MAX_LISTS] local list
 * ids, each with its own item count. Context-free so both the card and Settings
 * can use the same rules. An empty [entries] means "not chosen yet": the card
 * then resolves the Shopping list with [DEFAULT_COUNT], without ever writing
 * that fallback back to prefs.
 */
data class TodayListsChoice(val entries: List<Entry> = emptyList()) {

    /** One chosen list. [count] is how many of its open items the card shows. */
    data class Entry(val listId: String, val count: Int)

    /** Append [listId] with the default count, unless it is blank, chosen or full. */
    fun add(listId: String): TodayListsChoice = of(
        if (listId.isBlank() || entries.size >= MAX_LISTS || entries.any { it.listId == listId }) {
            entries
        } else {
            entries + Entry(listId, DEFAULT_COUNT)
        }
    )

    /**
     * Drop [listId], but never leave an empty choice: empty means "default to
     * Shopping" and must only be produced by not choosing anything at all.
     */
    fun remove(listId: String): TodayListsChoice {
        val kept = if (listId.isBlank()) entries else entries.filterNot { it.listId == listId }
        return of(if (kept.isEmpty()) entries else kept)
    }

    /** Swap [oldId] for [newId] in place, keeping its count. */
    fun replace(oldId: String, newId: String): TodayListsChoice = of(
        when {
            newId.isBlank() || entries.any { it.listId == newId } -> entries
            entries.none { it.listId == oldId } -> entries
            else -> entries.map {
                if (it.listId == oldId) Entry(newId, it.count) else it
            }
        }
    )

    /** Change one list's count, clamped to the supported range. */
    fun setCount(listId: String, count: Int): TodayListsChoice = of(
        entries.map {
            if (it.listId == listId) Entry(it.listId, count) else it
        }
    )

    companion object {
        const val MAX_LISTS = 3
        const val MIN_COUNT = 1
        const val MAX_COUNT = 5
        const val DEFAULT_COUNT = 3

        private const val FIELD_LISTS = "lists"
        private const val FIELD_ID = "id"
        private const val FIELD_COUNT = "count"

        fun default(): TodayListsChoice = TodayListsChoice()

        fun entry(listId: String, count: Int = DEFAULT_COUNT): Entry =
            Entry(listId, count.coerceIn(MIN_COUNT, MAX_COUNT))

        /** Normalises for both writing and reading: no blanks, no duplicates, no more than [MAX_LISTS]. */
        fun of(items: List<Entry>): TodayListsChoice = TodayListsChoice(normalize(items))

        /**
         * One prefs string for the whole choice. The default encodes as empty so a
         * fallback is never persisted. Counts are clamped and duplicates dropped
         * here too, keeping the stored form canonical.
         */
        fun encode(choice: TodayListsChoice): String {
            val normalized = normalize(choice.entries)
            if (normalized.isEmpty()) return ""
            val array = JSONArray()
            for (item in normalized) {
                array.put(
                    JSONObject()
                        .put(FIELD_ID, item.listId)
                        .put(FIELD_COUNT, item.count.coerceIn(MIN_COUNT, MAX_COUNT))
                )
            }
            return JSONObject().put(FIELD_LISTS, array).toString()
        }

        /**
         * Strict decode: anything other than the exact `{"lists":[{"id":…,"count":…}]}`
         * shape falls back to the default. Counts outside 1..5 are clamped; a fourth
         * list is capped and a repeated id keeps its first count.
         */
        fun decode(raw: String?): TodayListsChoice {
            if (raw.isNullOrBlank()) return default()
            return try {
                val root = JSONObject(raw)
                if (root.length() != 1 || !root.has(FIELD_LISTS)) return default()
                val array = root.get(FIELD_LISTS) as? JSONArray ?: return default()
                if (array.length() == 0) return default()
                val items = ArrayList<Entry>()
                for (i in 0 until array.length()) {
                    val item = array.get(i) as? JSONObject ?: return default()
                    if (item.length() != 2 || !item.has(FIELD_ID) || !item.has(FIELD_COUNT)) return default()
                    val id = item.get(FIELD_ID) as? String ?: return default()
                    if (id.isBlank()) return default()
                    val count = item.get(FIELD_COUNT) as? Int ?: return default()
                    items.add(Entry(id, count))
                }
                of(items)
            } catch (_: Exception) {
                default()
            }
        }

        private fun normalize(items: List<Entry>): List<Entry> {
            val seen = HashSet<String>()
            val result = ArrayList<Entry>()
            for (item in items) {
                if (item.listId.isBlank() || !seen.add(item.listId)) continue
                result.add(Entry(item.listId, item.count.coerceIn(MIN_COUNT, MAX_COUNT)))
                if (result.size == MAX_LISTS) break
            }
            return result
        }
    }
}
