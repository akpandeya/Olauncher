package app.olauncher.lists

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        val seeded = store.update { Lists().seedIfEmpty(it) }
        val read = store.read()
        assertEquals(seeded, read)
        assertEquals(listOf("Inbox", "Shopping"), read.lists.map { it.title })
        assertEquals(2, read.lists.size)
        assertTrue(read.lists.all { it.id.startsWith("l-") })
    }

    @Test
    fun `two updates build on each other`() {
        val withLists = store.update { Lists().seedIfEmpty(it) }
        val listId = withLists.lists.first { it.title == "Shopping" }.id
        val withItem = store.update { Lists().addItem(it, listId, "Oat  milk", 77L) }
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
        val updated = store.update { Lists().seedIfEmpty(it) }
        assertEquals(2, updated.lists.size)
        assertEquals(updated, store.read())
    }

    @Test
    fun `the store writes the exact encoded state`() {
        store.update { Lists().seedIfEmpty(it) }
        assertEquals(store.read(), ListsCodec.decode(file.readText(Charsets.UTF_8)))
    }

    @Test
    fun `deleting from the store is persisted`() {
        val withLists = store.update { Lists().seedIfEmpty(it) }
        val shoppingId = withLists.lists.first { it.title == "Shopping" }.id
        store.update { Lists().deleteList(it, shoppingId, 5L) }
        val read = store.read()
        assertEquals(listOf("Inbox"), read.lists.map { it.title })
    }

    @Test
    fun `a store over a missing parent folder still writes`() {
        val nested = File(tempDir, "nested")
        val nestedStore = ListsStore(File(nested, "lists.json"))
        val updated = nestedStore.update { Lists().seedIfEmpty(it) }
        assertEquals(updated, nestedStore.read())
    }
}
