package app.olauncher.res

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** The home Lists line must open detail without adding the overview to the Back stack. */
class HomeListsNavResourceTest {

    private fun action(id: String): Element {
        val file = listOf(File("src/main/res/navigation/nav_graph.xml"), File("app/src/main/res/navigation/nav_graph.xml"))
            .first { it.isFile }
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val actions = doc.getElementsByTagName("action")
        for (i in 0 until actions.length) {
            val element = actions.item(i) as Element
            if (element.getAttribute("android:id").substringAfterLast("/") == id) return element
        }
        error("No action $id in nav_graph.xml")
    }

    @Test
    fun `home opens list detail with Home left underneath for Back`() {
        val detail = action("action_mainFragment_to_listDetailFragment")
        assertEquals("@id/listDetailFragment", detail.getAttribute("app:destination"))
        assertEquals("@id/mainFragment", detail.getAttribute("app:popUpTo"))
        assertTrue(
            "popUpTo must be exclusive so Back lands on Home",
            detail.getAttribute("app:popUpToInclusive") != "true",
        )
    }

    @Test
    fun `the Lists fallback still has its global action`() {
        assertNotNull(action("action_global_listsFragment"))
    }
}
