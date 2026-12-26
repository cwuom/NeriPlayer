package moe.ouom.neriplayer.ui.bigscreen.home

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BigHomeModulesTest {
    @Test
    fun `online shelves are wanted by default`() {
        val modules = BigHomeModules()

        assertTrue(modules.wantsOnline(international = false))
        assertTrue(modules.wantsOnline(international = true))
    }

    @Test
    fun `switching every module off leaves nothing to load`() {
        val modules = BigHomeModules(visible = emptySet())

        assertFalse(modules.wantsOnline(international = false))
        assertTrue(modules.wantsOnline(international = true))
    }

    @Test
    fun `the international home only looks at its own feed`() {
        val modules = BigHomeModules(showInternationalFeed = false)

        assertTrue(modules.wantsOnline(international = false))
        assertFalse(modules.wantsOnline(international = true))
    }
}
