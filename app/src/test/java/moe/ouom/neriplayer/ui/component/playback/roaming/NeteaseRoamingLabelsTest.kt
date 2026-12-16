package moe.ouom.neriplayer.ui.component.playback.roaming

import moe.ouom.neriplayer.platform.netease.recommend.NeteaseRoamingModes
import moe.ouom.neriplayer.ui.screen.tab.home.HomeRoamingFeaturedModeIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseRoamingLabelsTest {

    @Test
    fun `every roaming mode has its own title`() {
        val untitled = NeteaseRoamingModes.all.filterNot(::hasNeteaseRoamingModeTitle).map { it.id }
        assertTrue("这些模式没有名称: $untitled", untitled.isEmpty())

        val titles = NeteaseRoamingModes.all.map(::neteaseRoamingModeTitleRes)
        assertEquals("不同模式不该共用同一个名称", titles.size, titles.toSet().size)
    }

    @Test
    fun `home card shortcuts all point at real modes`() {
        val unknown = HomeRoamingFeaturedModeIds.filter { NeteaseRoamingModes.byId(it) == null }
        assertTrue("首页快捷场景里有不存在的模式: $unknown", unknown.isEmpty())
    }
}
