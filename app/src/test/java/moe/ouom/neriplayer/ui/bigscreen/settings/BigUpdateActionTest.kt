package moe.ouom.neriplayer.ui.bigscreen.settings

import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateExternalBuild
import moe.ouom.neriplayer.core.update.AppUpdateState
import org.junit.Assert.assertEquals
import org.junit.Test

class BigUpdateActionTest {
    @Test
    fun `a build that only github has offers its download page`() {
        val build = AppUpdateExternalBuild("abc.12251200", "abc", null, "https://github.com/cwuom/NeriPlayer/actions", 0L)
        assertEquals(AppR.string.app_update_action_download_github, AppUpdateState.AvailableExternally(build).actionLabel)
        assertEquals(AppR.string.app_update_action_check, AppUpdateState.Checking.actionLabel)
        assertEquals("without a version there is nothing to retry", AppR.string.app_update_action_check, AppUpdateState.Failed(AppUpdateError.Install, null, null).actionLabel)
    }
}
