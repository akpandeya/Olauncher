package app.olauncher.res

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** The detail Back button is pinned outside the list and stays big and tappable. */
class DetailBackLayoutResourceTest {

    private fun resolveFile(relative: String): File =
        listOf(File(relative), File("app/$relative")).first { it.isFile }

    private fun document(relative: String) =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(resolveFile(relative))

    private fun childElements(element: Element): List<Element> {
        val nodes = element.childNodes
        return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }
    }

    private fun descendants(element: Element): List<Element> =
        childElements(element).flatMap { listOf(it) + descendants(it) }

    private fun byId(root: Element, id: String): Element? =
        descendants(root).firstOrNull { it.getAttribute("android:id").substringAfterLast("/") == id }

    private fun dp(value: String): Int =
        value.removeSuffix("dp").toIntOrNull() ?: error("Not a dp value: $value")

    @Test
    fun `the back row is a pinned sibling of the recycler without its own scrim`() {
        val root = document("src/main/res/layout/fragment_list_detail.xml").documentElement
        assertEquals("?attr/todayScrimColor", root.getAttribute("android:background"))
        val children = childElements(root)
        assertEquals("rvItems", children[0].getAttribute("android:id").substringAfterLast("/"))
        assertEquals("backBar", children[1].getAttribute("android:id").substringAfterLast("/"))
        assertEquals("composer", children[2].getAttribute("android:id").substringAfterLast("/"))
        assertTrue(children[0].childNodes.length == 0 || descendants(children[0]).none {
            it.getAttribute("android:id").substringAfterLast("/") == "btnBack"
        })

        val bar = children[1]
        assertEquals("match_parent", bar.getAttribute("android:layout_width"))
        assertFalse("the root scrim is the only one", bar.hasAttribute("android:background"))
        assertEquals("true", bar.getAttribute("android:clickable"))
        assertEquals("12dp", bar.getAttribute("android:paddingHorizontal"))
        assertNotNull("btnBack must be in the pinned row", byId(bar, "btnBack"))
    }

    @Test
    fun `the pinned button keeps the old look and a 96 by 56 target`() {
        val root = document("src/main/res/layout/fragment_list_detail.xml").documentElement
        val back = byId(root, "btnBack") ?: error("btnBack missing from fragment_list_detail.xml")
        assertTrue("${back.getAttribute("android:minHeight")} too short", dp(back.getAttribute("android:minHeight")) >= 56)
        assertTrue("${back.getAttribute("android:minWidth")} too narrow", dp(back.getAttribute("android:minWidth")) >= 96)
        assertEquals("@string/lists_back", back.getAttribute("android:contentDescription"))
        assertEquals("@id/rvItems", back.getAttribute("android:accessibilityTraversalBefore"))
        assertEquals("?attr/selectableItemBackground", back.getAttribute("android:background"))
        assertEquals("true", back.getAttribute("android:focusable"))
        assertTrue("arrow must stay inside the target", childElements(back).any {
            it.tagName == "ImageView" && it.getAttribute("android:src") == "@drawable/ic_chevron_start"
        })
        assertTrue("label must stay inside the target", childElements(back).any {
            it.tagName == "TextView" && it.getAttribute("android:text") == "@string/lists_title"
        })
    }

    @Test
    fun `the clickable bar is not a screen-reader stop but the button is`() {
        val root = document("src/main/res/layout/fragment_list_detail.xml").documentElement
        val bar = childElements(root).first {
            it.getAttribute("android:id").substringAfterLast("/") == "backBar"
        }
        assertEquals("no", bar.getAttribute("android:importantForAccessibility"))
        val back = byId(bar, "btnBack") ?: error("btnBack missing from the pinned row")
        assertEquals("@string/lists_back", back.getAttribute("android:contentDescription"))
        assertEquals("@id/rvItems", back.getAttribute("android:accessibilityTraversalBefore"))
    }

    @Test
    fun `the scrolling header no longer owns the back button or a fixed status-bar gap`() {
        val root = document("src/main/res/layout/item_list_detail_header.xml").documentElement
        assertNotNull(byId(root, "tvListTitle"))
        assertNotNull(byId(root, "tvListMeta"))
        assertNotNull(byId(root, "btnOverflow"))
        assertNull(byId(root, "btnBack"))
        assertFalse("40dp top padding hid the button under the status bar", root.getAttribute("android:paddingTop") == "40dp")
        assertFalse(
            "the adapter must not look for a Back row inside the recycler",
            resolveFile("src/main/java/app/olauncher/ui/lists/ListDetailAdapter.kt").readText().contains("btnBack"),
        )
    }

    @Test
    fun `the fragment wires the pinned button and the real top insets`() {
        val source = resolveFile("src/main/java/app/olauncher/ui/lists/ListDetailFragment.kt").readText()
        assertTrue(source.contains("binding.btnBack.setOnClickListener { onBackClick() }"))
        assertTrue(source.contains("WindowInsets.Type.statusBars()"))
        assertTrue(source.contains("WindowInsets.Type.displayCutout()"))
        assertTrue(source.contains("DetailTopInset.top("))
        assertTrue(source.contains("b.rvItems.updateLayoutParams<FrameLayout.LayoutParams> { topMargin = bar.height }"))
        // The keyboard/nav-bar behaviour must survive the added top inset.
        assertTrue(source.contains("ImeInset.pinnedBottomPadding("))
    }

    @Test
    fun `the list viewport starts below the pinned bar, not under it`() {
        val recycler = childElements(document("src/main/res/layout/fragment_list_detail.xml").documentElement)[0]
        assertEquals("rvItems", recycler.getAttribute("android:id").substringAfterLast("/"))
        assertFalse("top padding still lets rows draw behind the bar", recycler.hasAttribute("android:paddingTop"))

        val source = resolveFile("src/main/java/app/olauncher/ui/lists/ListDetailFragment.kt").readText()
        assertTrue("the viewport must move with the bar's height", source.contains("topMargin = bar.height"))
        assertFalse("top padding would leave the viewport under the bar", source.contains("b.rvItems.updatePadding(top ="))
    }

    @Test
    fun `the list viewport ends at the composer's top edge, not under it`() {
        val children = childElements(document("src/main/res/layout/fragment_list_detail.xml").documentElement)
        val recycler = children[0]
        val composer = children[2]
        assertEquals("composer", composer.getAttribute("android:id").substringAfterLast("/"))
        assertEquals("bottom", composer.getAttribute("android:layout_gravity"))
        assertEquals("wrap_content", composer.getAttribute("android:layout_height"))
        // Breathing room below the last item, inside the viewport.
        assertEquals("24dp", recycler.getAttribute("android:paddingBottom"))

        val source = resolveFile("src/main/java/app/olauncher/ui/lists/ListDetailFragment.kt").readText()
        val follow = Regex(
            "binding\\.composer\\.addOnLayoutChangeListener \\{ composer,[^}]*?" +
                "b\\.rvItems\\.updateLayoutParams<FrameLayout\\.LayoutParams> " +
                "\\{ bottomMargin = composer\\.height \\}",
        )
        assertTrue("the viewport must move with the composer's height", follow.containsMatchIn(source))
        assertFalse(
            "bottom padding would leave the viewport under the composer",
            source.contains("b.rvItems.updatePadding("),
        )
    }

    @Test
    fun `side system bars and cutouts widen the pinned bar, never the item list`() {
        val source = resolveFile("src/main/java/app/olauncher/ui/lists/ListDetailFragment.kt").readText()
        assertTrue(source.contains("WindowInsets.Type.systemBars()"))
        assertTrue(source.contains("DetailTopInset.horizontal("))
        assertTrue(source.contains("left = horizontal.left"))
        assertTrue(source.contains("right = horizontal.right"))
        assertFalse("the item list keeps its own padding", source.contains("b.rvItems.updatePadding(left ="))
        assertFalse("the item list keeps its own padding", source.contains("b.rvItems.updatePadding(right ="))
    }

}
