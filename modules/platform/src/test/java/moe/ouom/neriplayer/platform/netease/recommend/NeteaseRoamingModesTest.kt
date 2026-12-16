package moe.ouom.neriplayer.platform.netease.recommend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseRoamingModesTest {

    @Test
    fun `mode ids are unique so a stored id resolves to one mode`() {
        val ids = NeteaseRoamingModes.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `top level modes send no sub mode`() {
        NeteaseRoamingModes.inGroup(NeteaseRoamingGroup.MODE).forEach { mode ->
            assertEquals(mode.id, mode.mode)
            assertNull(mode.subMode)
        }
    }

    @Test
    fun `every scene is requested through SCENE_RCMD with its own code`() {
        val scenes = NeteaseRoamingModes.all.filter { it.group != NeteaseRoamingGroup.MODE }
        assertEquals(42, scenes.size)
        scenes.forEach { scene ->
            assertEquals("SCENE_RCMD", scene.mode)
            assertEquals(scene.id, scene.subMode)
        }
    }

    @Test
    fun `server side spellings are kept verbatim`() {
        assertTrue(NeteaseRoamingModes.byId("ORIGINAL_MUSICIAL") != null)
        assertTrue(NeteaseRoamingModes.byId("FRANCH") != null)
        assertNull(NeteaseRoamingModes.byId("FRENCH"))
    }

    @Test
    fun `unknown or missing id resolves to null`() {
        assertNull(NeteaseRoamingModes.byId(null))
        assertNull(NeteaseRoamingModes.byId("NOT_A_MODE"))
    }
}
