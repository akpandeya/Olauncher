package app.olauncher.lists

import java.io.File
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files

class ListsStoreTest {

    private lateinit var tempDir: File
    private lateinit var store: ListsStore
    private lateinit var file: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("lists_store_test").toFile()
        file = File(tempDir, "lists.json")
        store = ListsStore(file)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `a missing file reads as an empty state`() {
        assertEquals(ListsState(), store.read())
    }

    @Test
    fun `a corrupt file reads as an empty state`() {
        file.writeText("{ definitely not lists")
        assertEquals(ListsState(), store.read())
    }

    @Test
    fun `update persists and read round trips the state`() {
        val seeded = store.update { Lists.seedIfEmpty(it) }
        val read = store.read()
        assertEquals(seeded, read)
        assertEquals(listOf("Inbox", "Shopping"), read.lists.map { it.title })
        assertEquals(2, read.lists.size)
        assertTrue(read.lists.all { it.id.startsWith("l-") })
    }

    @Test
    fun `a picked item round trips and old files decode as not picked`() {
        val stored = ListsState(
            items = listOf(
                TodoItem(id = "i-1", listId = "l-1", title = "Potato", picked = true, created = 1, updated = 2),
            ),
        )
        file.writeText(ListsCodec.encode(stored))
        assertEquals(stored, store.read())
        val legacy = ListsCodec.decode(
            """{"items":[{"id":"i-1","listId":"l-1","title":"Potato","created":1,"updated":2}]}""",
        )
        assertFalse(legacy.items.single().picked)
    }

    @Test
    fun `two updates build on each other`() {
        val withLists = store.update { Lists.seedIfEmpty(it) }
        val listId = withLists.lists.first { it.title == "Shopping" }.id
        val withItem = store.update { Lists.addItem(it, listId, "Oat  milk", 77L) }
        assertEquals(1, withItem.items.size)
        assertEquals("Oat milk", withItem.items.single().title)

        // A fresh instance over the same file sees both updates.
        val second = ListsStore(file)
        val read = second.read()
        assertEquals(listOf("Inbox", "Shopping"), read.lists.map { it.title })
        assertEquals(listOf("Oat milk"), read.items.map { it.title })
        assertEquals(77L, read.items.single().created)
    }

    @Test
    fun `update with no actual change does not write the file`() {
        store.update { it }
        assertFalse("No file should exist after a no-op update", file.exists())
    }

    @Test
    fun `update over a corrupt file starts from empty and rewrites it`() {
        file.writeText("garbage {")
        val updated = store.update { Lists.seedIfEmpty(it) }
        assertEquals(2, updated.lists.size)
        assertEquals(updated, store.read())
    }

    @Test
    fun `a corrupt file is copied aside before the first write`() {
        val garbage = "{ definitely not lists"
        file.writeText(garbage)
        val updated = store.update { Lists.seedIfEmpty(it) }
        assertEquals(2, updated.lists.size)
        assertEquals(updated, store.read())
        val backups = corruptBackups()
        assertEquals(1, backups.size)
        assertEquals(garbage, backups.single().readText(Charsets.UTF_8))
    }

    @Test
    fun `an existing file that decodes to an empty state is preserved before the first write`() {
        file.writeText("""{"lists": [], "items": []}""")
        val updated = store.update { Lists.seedIfEmpty(it) }
        assertEquals(2, updated.lists.size)
        assertEquals(1, corruptBackups().size)
        assertEquals("""{"lists": [], "items": []}""", corruptBackups().single().readText(Charsets.UTF_8))
    }

    @Test
    fun `the corrupt copy is made only before the first write`() {
        file.writeText("garbage {")
        store.update { Lists.seedIfEmpty(it) }
        val shoppingId = store.read().lists.first { it.title == "Shopping" }.id
        store.update { Lists.addItem(it, shoppingId, "milk", 7L) }
        assertEquals(1, corruptBackups().size)
    }

    @Test
    fun `no corrupt copy is made when the file does not exist`() {
        store.update { Lists.seedIfEmpty(it) }
        assertTrue(corruptBackups().isEmpty())
    }

    @Test
    fun `a no-op update over a corrupt file changes nothing`() {
        val garbage = "garbage {"
        file.writeText(garbage)
        store.update { it }
        assertEquals(garbage, file.readText(Charsets.UTF_8))
        assertTrue(corruptBackups().isEmpty())
    }

    @Test
    fun `update lets a failed read propagate and writes nothing`() {
        val dirStore = ListsStore(file)
        assertTrue(file.mkdirs())
        assertThrows(IOException::class.java) { dirStore.update { Lists.seedIfEmpty(it) } }
        assertTrue("The directory was not replaced by a file", file.isDirectory)
        assertFalse("No temp file may be left over", File(tempDir, "lists.json.tmp").exists())
        // read() stays safe for UI callers and never leads to a write.
        assertEquals(ListsState(), dirStore.read())
        assertFalse(file.isFile)
    }

    private fun corruptBackups(): List<File> {
        return tempDir.listFiles { f -> f.name.startsWith("lists.json.corrupt-") }!!.toList()
    }

    @Test
    fun `the store writes the exact encoded state`() {
        store.update { Lists.seedIfEmpty(it) }
        assertEquals(store.read(), ListsCodec.decode(file.readText(Charsets.UTF_8)))
    }

    @Test
    fun `deleting from the store is persisted`() {
        val withLists = store.update { Lists.seedIfEmpty(it) }
        val shoppingId = withLists.lists.first { it.title == "Shopping" }.id
        store.update { Lists.deleteList(it, shoppingId, 5L) }
        val read = store.read()
        assertEquals(listOf("Inbox"), read.lists.map { it.title })
    }

    @Test
    fun `a store over a missing parent folder still writes`() {
        val nested = File(tempDir, "nested")
        val nestedStore = ListsStore(File(nested, "lists.json"))
        val updated = nestedStore.update { Lists.seedIfEmpty(it) }
        assertEquals(updated, nestedStore.read())
    }
}
