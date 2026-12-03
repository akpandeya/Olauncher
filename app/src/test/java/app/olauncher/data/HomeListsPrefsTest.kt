package app.olauncher.data

import android.content.ContextWrapper
import android.content.SharedPreferences
import app.olauncher.data.store.Backup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HomeListsPrefsTest {

    private class FakeEditor(private val map: MutableMap<String, Any?>) : SharedPreferences.Editor {
        private val pending = mutableMapOf<String, Any?>()
        override fun putString(key: String, value: String?) = apply { pending[key] = value }
        override fun putStringSet(key: String, values: MutableSet<String>?) = apply { pending[key] = values }
        override fun putInt(key: String, value: Int) = apply { pending[key] = value }
        override fun putLong(key: String, value: Long) = apply { pending[key] = value }
        override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
        override fun remove(key: String) = apply { pending.remove(key) }
        override fun clear() = apply { map.clear() }
        override fun commit(): Boolean { apply(); return true }
        override fun apply() { map.putAll(pending); pending.clear() }
    }

    private class FakePrefs(private val map: MutableMap<String, Any?>) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String, defValue: String?): String? = (map[key] as? String) ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = FakeEditor(map)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    private class FakeContext(private val prefs: SharedPreferences) : ContextWrapper(null) {
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
    }

    @Test
    fun `the home list choice has its own key and survives a read`() {
        val stored = mutableMapOf<String, Any?>()
        val prefs = Prefs(FakeContext(FakePrefs(stored)))
        assertEquals("", prefs.homeListsId)
        prefs.homeListsId = "l-errand-42"
        assertEquals("l-errand-42", prefs.homeListsId)
        assertEquals(mapOf(Prefs.HOME_LISTS_ID to "l-errand-42"), stored)
        assertFalse("the home line toggle key stays untouched", "HOME_NOTES" in stored)
        assertEquals(true, prefs.homeNotes)
        prefs.homeNotes = false
        assertFalse(prefs.homeNotes)
        assertEquals(false, stored["HOME_NOTES"])
    }

    @Test
    fun `the chosen list id is backed up with the lists rather than treated as device state`() {
        assertFalse(Backup.isVolatileKey(Prefs.HOME_LISTS_ID))
        val exported = Backup.filterPrefs(mapOf(Prefs.HOME_LISTS_ID to "l-errand-42"))
        assertEquals("l-errand-42", exported[Prefs.HOME_LISTS_ID])
    }

    @Test
    fun `the Today lists choice has its own key and leaves the home line choice alone`() {
        val stored = mutableMapOf<String, Any?>()
        val prefs = Prefs(FakeContext(FakePrefs(stored)))
        assertEquals("", prefs.todayListsChoice)
        prefs.homeListsId = "l-home-choice"
        prefs.todayListsChoice = "{\"lists\":[{\"id\":\"l-shopping\",\"count\":2}]}"
        assertEquals(
            "{\"lists\":[{\"id\":\"l-shopping\",\"count\":2}]}",
            prefs.todayListsChoice,
        )
        assertEquals("l-home-choice", prefs.homeListsId)
        assertEquals("l-home-choice", stored[Prefs.HOME_LISTS_ID])
        assertEquals(2, stored.size)
    }

    @Test
    fun `the Today lists choice is backed up like the home line choice`() {
        val raw = "{\"lists\":[{\"id\":\"l-shopping\",\"count\":2}]}"
        assertFalse(Backup.isVolatileKey(Prefs.TODAY_LISTS_CHOICE))
        val exported = Backup.filterPrefs(
            mapOf(
                Prefs.TODAY_LISTS_CHOICE to raw,
                Prefs.HOME_LISTS_ID to "l-home-choice",
            ),
        )
        assertEquals(raw, exported[Prefs.TODAY_LISTS_CHOICE])
        assertEquals("l-home-choice", exported[Prefs.HOME_LISTS_ID])
        val merged = Backup.mergeKeepingVolatile(
            mapOf(Prefs.TODAY_LISTS_CHOICE to ""),
            mapOf(Prefs.TODAY_LISTS_CHOICE to raw),
        )
        assertEquals(raw, merged[Prefs.TODAY_LISTS_CHOICE])
    }
}
