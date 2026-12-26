package moe.ouom.neriplayer.ui.screen.tab.settings.update

import java.io.File
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateExternalBuild
import moe.ouom.neriplayer.core.update.AppUpdateState
import moe.ouom.neriplayer.core.update.AppUpdateTestFixtures
import moe.ouom.neriplayer.core.update.download.AppUpdateProgress
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsSections
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsHomeGroups
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.backTargetPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsPageForSection
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsSearchScrollAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateSettingsWiringTest {

    @Test
    fun `update page opens from about and returns there`() {
        assertEquals(SettingsPage.About, SettingsHomeGroups.last().pages.last())
        assertTrue(SettingsPage.AppUpdate !in SettingsHomeGroups.flatMap { it.pages })
        assertEquals(SettingsPage.About, SettingsPage.AppUpdate.backTargetPage())
        assertEquals(AutoSettingsSchema.appUpdate.metadata.titleRes, SettingsPage.AppUpdate.titleRes)
        assertEquals(SettingsPage.AppUpdate, settingsPageForSection(AutoSettingsSections.appUpdate))
        listOf(
            "app_update_check_enabled", "app_update_channel", "app_update_delta_enabled",
            "app_update_github_proxy_enabled", "app_update_github_proxy_address"
        ).forEach { key ->
            assertEquals(SettingsPage.AppUpdate, AutoSettingsMetadata.requireSetting(key).settingsPage())
        }
        assertEquals(2, settingsSearchScrollAnchor(SettingsPage.AppUpdate, "setting:app_update_channel").itemIndex)
        assertEquals(3, settingsSearchScrollAnchor(SettingsPage.About, "manual:about_debug").itemIndex)
    }

    @Test
    fun `update checks stay off and release stays the default channel`() {
        assertFalse(AutoSettingsSchema.appUpdate.updateCheckEnabled.defaultValue)
        assertTrue(AutoSettingsSchema.appUpdate.deltaUpdateEnabled.defaultValue)
        assertFalse(AutoSettingsSchema.appUpdate.gitHubProxyEnabled.defaultValue)
        assertEquals("", AutoSettingsSchema.appUpdate.gitHubProxyAddress.defaultValue)
        assertEquals(
            AppUpdateChannel.Release,
            AppUpdateChannel.fromStorage(AutoSettingsSchema.appUpdate.updateChannel.defaultValue)
        )
        assertEquals(AppUpdateChannel.Release, AppUpdateChannel.fromStorage("unknown"))
    }

    @Test
    fun `only switching to a preview channel asks for confirmation`() {
        assertTrue(channelChangeNeedsWarning(AppUpdateChannel.Release, AppUpdateChannel.Nightly))
        assertTrue(channelChangeNeedsWarning(AppUpdateChannel.Nightly, AppUpdateChannel.Ci))
        assertFalse(channelChangeNeedsWarning(AppUpdateChannel.Ci, AppUpdateChannel.Release))
        assertFalse(channelChangeNeedsWarning(AppUpdateChannel.Nightly, AppUpdateChannel.Nightly))
    }

    @Test
    fun `status presentation follows the update state`() {
        val candidate = AppUpdateTestFixtures.candidate()
        val progress = AppUpdateProgress(AppUpdateProgress.Stage.Download, 1, 2, usingDelta = true)
        val expected = mapOf<AppUpdateState, Pair<Int, AppUpdateTone>>(
            AppUpdateState.Idle to (R.string.app_update_status_idle to AppUpdateTone.Neutral),
            AppUpdateState.Checking to (R.string.app_update_status_checking to AppUpdateTone.Neutral),
            AppUpdateState.UpToDate("v", currentIsNewer = false, checkedAt = 0) to
                (R.string.app_update_status_up_to_date to AppUpdateTone.Positive),
            AppUpdateState.UpToDate("v", currentIsNewer = true, checkedAt = 0) to
                (R.string.app_update_status_up_to_date to AppUpdateTone.Positive),
            AppUpdateState.NoCompatibleBuild("v") to (R.string.app_update_status_incompatible to AppUpdateTone.Warning),
            AppUpdateState.Available(candidate) to (R.string.app_update_status_available to AppUpdateTone.Accent),
            AppUpdateState.AvailableExternally(AppUpdateExternalBuild("v", "c", null, "u", 1)) to
                (R.string.app_update_status_available_ci to AppUpdateTone.Accent),
            AppUpdateState.Downloading(candidate, progress) to
                (R.string.app_update_status_downloading_delta to AppUpdateTone.Accent),
            AppUpdateState.Downloading(candidate, progress.copy(stage = AppUpdateProgress.Stage.Patch)) to
                (R.string.app_update_status_patching to AppUpdateTone.Accent),
            AppUpdateState.Installing(candidate, File("a.apk")) to
                (R.string.app_update_status_installing to AppUpdateTone.Accent),
            AppUpdateState.Failed(AppUpdateError.RateLimited) to (R.string.app_update_status_check_failed to AppUpdateTone.Error),
            AppUpdateState.Failed(AppUpdateError.Verification, candidate) to (R.string.app_update_status_failed to AppUpdateTone.Error)
        )
        expected.forEach { (state, pair) ->
            val presentation = appUpdateStatusPresentation(state)
            assertEquals(state.toString(), pair, presentation.titleRes to presentation.tone)
        }
        assertEquals(
            R.string.app_update_status_newer_than_channel,
            appUpdateStatusPresentation(AppUpdateState.UpToDate("v", currentIsNewer = true, checkedAt = 0)).detailRes
        )
        assertEquals(
            R.string.app_update_error_rate_limited,
            appUpdateStatusPresentation(AppUpdateState.Failed(AppUpdateError.RateLimited)).detailRes
        )
    }

    @Test
    fun `every error and channel has its own text`() {
        assertEquals(AppUpdateError.entries.size, AppUpdateError.entries.map { it.messageRes() }.toSet().size)
        assertEquals(AppUpdateChannel.entries.size, AppUpdateChannel.entries.map { it.labelRes() }.toSet().size)
        assertEquals(AppUpdateChannel.entries.size, AppUpdateChannel.entries.map { it.descriptionRes() }.toSet().size)
    }
}
