package foo.tomu.ui

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigatorTest {
    private fun Navigator.savedAndRestored(): Navigator {
        val saved = with(Navigator.Saver) { SaverScope { true }.save(this@savedAndRestored) }
        return Navigator.Saver.restore(saved!!)!!
    }

    @Test
    fun `back pops to the overview and then lets the system close`() {
        val nav = Navigator()
        assertEquals(Screen.Overview, nav.current)
        nav.open(Screen.ListDetail("a"))
        nav.open(Screen.ListShare("a"))

        assertTrue(nav.back())
        assertEquals(Screen.ListDetail("a"), nav.current)
        assertTrue(nav.back())
        assertEquals(Screen.Overview, nav.current)
        assertFalse(nav.back())
        assertEquals(Screen.Overview, nav.current)
    }

    @Test
    fun `replace takes the place of the current screen and home goes to the overview`() {
        val nav = Navigator()
        nav.open(Screen.Link("d"))
        nav.replace(Screen.ListDetail("d"))
        assertEquals(Screen.ListDetail("d"), nav.current)
        assertTrue(nav.back())
        assertEquals(Screen.Overview, nav.current)

        nav.open(Screen.Settings)
        nav.open(Screen.Bin)
        nav.home()
        assertEquals(Screen.Overview, nav.current)
        assertFalse(nav.canGoBack)
    }

    @Test
    fun `viaShare holds from a link while its list is on screen`() {
        val nav = Navigator()
        assertFalse(nav.viaShare)
        nav.open(Screen.Link("d"))
        assertTrue(nav.viaShare)
        nav.replace(Screen.ListDetail("d"))
        assertTrue(nav.viaShare)
        nav.open(Screen.ListShare("d"))
        assertTrue(nav.viaShare)
        nav.back()
        assertTrue(nav.viaShare)
        nav.back()
        assertFalse(nav.viaShare)
        nav.open(Screen.ListDetail("d"))
        assertFalse(nav.viaShare)
    }

    @Test
    fun `viaShare survives saving and restoring`() {
        val nav = Navigator()
        nav.open(Screen.Link("d"))
        nav.replace(Screen.ListDetail("d"))

        val restored = nav.savedAndRestored()

        assertEquals(Screen.ListDetail("d"), restored.current)
        assertTrue(restored.viaShare)
        assertTrue(restored.back())
        assertEquals(Screen.Overview, restored.current)
        assertFalse(restored.viaShare)
    }

    @Test
    fun `every screen survives saving and restoring`() {
        val screens = listOf(
            Screen.ListDetail("a"),
            Screen.ListShare("a"),
            Screen.Labels,
            Screen.LabelShare("b"),
            Screen.Settings,
            Screen.Bin,
            Screen.Licences,
            Screen.Link(""),
        )
        val nav = Navigator()
        screens.forEach(nav::open)

        val restored = nav.savedAndRestored()

        val seen = generateSequence { restored.current.takeIf { restored.back() } }.toList()
        assertEquals(screens.reversed(), seen)
    }
}
