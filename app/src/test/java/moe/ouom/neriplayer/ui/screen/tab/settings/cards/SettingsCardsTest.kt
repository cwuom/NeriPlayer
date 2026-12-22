package moe.ouom.neriplayer.ui.screen.tab.settings.cards

import android.content.res.Resources
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.ksp.annotations.SettingUiType
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsHomeGroups
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.backTargetPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.buildSettingsSearchEntries
import moe.ouom.neriplayer.ui.screen.tab.settings.page.destination
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsCardOf
import moe.ouom.neriplayer.ui.settings.retiredSettingKeys
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito

class SettingsCardsTest {
    private val resources = Mockito.mock(Resources::class.java) { call -> "text".takeIf { call.method.name == "getString" } }

    @Test
    fun everyRowBelongsToExactlyOneCard() {
        val repeated = SettingsCard.entries.flatMap(SettingsCard::targets).groupBy { it }.filter { it.value.size > 1 }

        assertEquals(emptySet<String>(), repeated.keys)
    }

    @Test
    fun everyCardRowIsARealSetting() {
        val keys = AutoSettingsMetadata.settings.map { "setting:${it.keyName}" }.toSet() + ControlLayoutRows
        val unknown = SettingsCard.entries.flatMap(SettingsCard::targets)
            .filter { it.startsWith("setting:") && it !in keys }

        assertEquals(emptyList<String>(), unknown)
    }

    @Test
    fun everyCardOnAPageMadeOfCardsIsDrawn() {
        val missing = SettingsCard.entries.filter { it.page !in SelfLaidOutPages && it !in SettingsCardContents }

        assertEquals(emptyList<SettingsCard>(), missing)
    }

    @Test
    fun everySearchResultLeadsToACardOnItsPage() {
        val lost = listOf(false, true).flatMap { international ->
            buildSettingsSearchEntries(resources, international, unavailableKeys = retiredSettingKeys)
        }.filterNot { it.targetId.startsWith("page:") }
            .filter { settingsCardOf(it.targetId)?.page != it.page }
            .map { "${it.id} -> ${it.targetId} on ${it.page}" }
            .distinct()

        assertEquals(emptyList<String>(), lost)
    }

    @Test
    fun everyVisibleSettingHasASearchResult() {
        val found = buildSettingsSearchEntries(resources, unavailableKeys = retiredSettingKeys)
            .map { it.id }.toSet()
        val missing = AutoSettingsMetadata.settings
            .filter { it.ui != SettingUiType.None && it.titleRes != 0 && it.keyName !in retiredSettingKeys }
            .map { "setting:${it.keyName}" }
            .filterNot { it in found }

        assertEquals(emptyList<String>(), missing)
    }

    @Test
    fun everyPageCanBeReachedFromTheSettingsHome() {
        val home = SettingsHomeGroups.flatMap { it.pages }
        assertEquals("a page is listed once", home.distinct(), home)

        val unreachable = SettingsPage.entries.filter { it.destination == it }.filter { page ->
            generateSequence(page) { it.backTargetPage() }.last() !in home
        }
        assertEquals(emptyList<SettingsPage>(), unreachable)
    }

    private companion object {
        // 播放控件布局由 SettingsRepository 直接保存，不在自动生成的设置表里
        val ControlLayoutRows = setOf(
            "setting:nowplaying_control_placement", "setting:nowplaying_control_size", "setting:lyrics_control_size"
        )

        val SelfLaidOutPages = setOf(
            SettingsPage.Accounts, SettingsPage.Backup, SettingsPage.ListenTogether,
            SettingsPage.UsbExclusive, SettingsPage.AppUpdate, SettingsPage.About
        )
    }
}
