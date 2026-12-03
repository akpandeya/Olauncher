package app.olauncher.res

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test

class ListsCheckboxResourceTest {

    @Test
    fun `lists item checkbox uses TodayCardBody`() {
        val file = listOf(
            File("src/main/res/layout/item_list_checkbox.xml"),
            File("app/src/main/res/layout/item_list_checkbox.xml"),
        ).firstOrNull { it.isFile } ?: error("item_list_checkbox.xml not found")
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        val doc = factory.newDocumentBuilder().parse(file)
        val root = doc.documentElement
        assertEquals("CheckBox", root.tagName)
        assertEquals("@style/TodayCardBody", root.getAttribute("style"))
    }
}
