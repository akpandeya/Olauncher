package app.olauncher.res

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element

/** The home Lists line must reach the detail through the overview, so Back steps back twice. */
class HomeListsNavResourceTest {

    private fun resolveFile(relative: String): File =
        listOf(File(relative), File("app/$relative")).first { it.isFile }

    private fun graph(): Document {
        val file = resolveFile("src/main/res/navigation/nav_graph.xml")
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
    }

    private fun actions(doc: Document): List<Element> {
        val nodes = doc.getElementsByTagName("action")
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun action(id: String): Element =
        actions(graph()).firstOrNull { it.getAttribute("android:id").substringAfterLast("/") == id }
            ?: error("No action $id in nav_graph.xml")

    private fun hasAction(id: String): Boolean =
        actions(graph()).any { it.getAttribute("android:id").substringAfterLast("/") == id }

    private fun source(relative: String): String = resolveFile(relative).readText()

    @Test
    fun `home line opens detail through the Lists screen`() {
        // The old shortcut popped straight from Home to detail; it would make
        // one Back skip the overview entirely.
        assertFalse("home-to-detail shortcut must be removed", hasAction("action_mainFragment_to_listDetailFragment"))
        assertEquals("@id/listsFragment", action("action_global_listsFragment").getAttribute("app:destination"))
        val toDetail = action("action_listsFragment_to_listDetailFragment")
        assertEquals("@id/listDetailFragment", toDetail.getAttribute("app:destination"))
        assertFalse("the overview must stay on the stack under detail", toDetail.hasAttribute("app:popUpTo"))

        val homeLine = source("src/main/java/app/olauncher/ui/HomeFragmentListsLine.kt")
        assertTrue(homeLine.contains("R.id.action_global_listsFragment"))
        assertTrue(homeLine.contains("ListsFragment.ARG_LIST_ID to it"))
        assertFalse(homeLine.contains("action_mainFragment_to_listDetailFragment"))
    }

    @Test
    fun `the Lists fallback still has its global action`() {
        assertNotNull(action("action_global_listsFragment"))
    }

    @Test
    fun `the list argument is consumed so returning or recreating Lists does not reopen detail`() {
        val lists = source("src/main/java/app/olauncher/ui/lists/ListsFragment.kt")
        assertTrue(lists.contains("R.id.action_listsFragment_to_listDetailFragment"))
        assertTrue(lists.contains("arguments?.remove(ARG_LIST_ID)"))
        assertTrue(lists.contains("currentBackStackEntry?.arguments?.remove(ARG_LIST_ID)"))
        assertTrue(
            "the argument must be consumed before it can open detail",
            lists.indexOf("arguments?.remove(ARG_LIST_ID)") < lists.indexOf("openList(id)"),
        )

        val detail = source("src/main/java/app/olauncher/ui/lists/ListDetailFragment.kt")
        assertTrue(
            Regex("override fun onBackClick\\(\\) \\{\\s*findNavController\\(\\)\\.popBackStack\\(\\)")
                .containsMatchIn(detail),
        )
    }

    @Test
    fun `a fast double tap on the home line cannot push two screens`() {
        val homeLine = source("src/main/java/app/olauncher/ui/HomeFragmentListsLine.kt")
        assertTrue(homeLine.contains("listsLineLaunchGate.tryLaunch()"))
        val home = source("src/main/java/app/olauncher/ui/HomeFragment.kt")
        assertTrue("the gate reopens when Home is in front again", home.contains("listsLineLaunchGate.reset()"))
    }
}
