package moe.ouom.neriplayer.data.settings

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.settings.generated.AutoSettings
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository
import moe.ouom.neriplayer.ksp.annotations.SettingAccessMode
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AutoSettingsDelegationTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `plain settings are shared and wrapped ones stay in the generated class`() {
        val shared = settersOf(AutoSettings::class.java)
        val generated = settersOf(AutoSettingsRepository::class.java)

        assertEquals(count(SettingAccessMode.ReadWrite), shared.size)
        assertEquals(count(SettingAccessMode.Wrapped), (generated - shared).size)
        // 这几项写入时还要更新启动快照、通知正在放的房间、丢掉旧的更新结果，或者开始、取消下载，直接写会漏掉
        val doMoreOnSave = setOf(
            "setDohEndpoint", "setDownloadFollowPlaybackAudioQuality", "setDownloadParallelism",
            "setLanNudgeMs", "setProxyEndpoint", "setUpdateChannel", "setWordAlignmentEnabled"
        )
        assertEquals(doMoreOnSave, doMoreOnSave intersect (generated - shared))
    }

    @Test
    fun `the repository and the generated class read and write the same value`() = withSettings { settings ->
        val generated = AutoSettingsRepository(context)

        settings.setLiquidGlassEnabled(false)
        assertEquals(false, generated.liquidGlassEnabledFlow.first())
        generated.setLiquidGlassEnabled(true)
        assertEquals(true, settings.liquidGlassEnabledFlow.first())
    }

    @Test
    fun `handwritten writes win when called through the shared interface`() = withSettings { settings ->
        settings.setExternalBluetoothLyricsEnabled(false)
        settings.setExternalBluetoothTranslationEnabled(false)

        (settings as AutoSettings).setDynamicIslandLyricsEnabled(true)

        assertEquals(true, settings.dynamicIslandLyricsEnabledFlow.first())
        assertEquals(true, settings.externalBluetoothLyricsEnabledFlow.first())
        assertEquals(true, settings.externalBluetoothTranslationEnabledFlow.first())
    }

    private fun settersOf(type: Class<*>) =
        type.methods.map { it.name }.filterTo(mutableSetOf()) { it.startsWith("set") }

    private fun count(access: SettingAccessMode) = AutoSettingsMetadata.settings.count { it.access == access }

    private fun withSettings(test: suspend (SettingsRepository) -> Unit) = runTest {
        IsolatedSettingsDataStore.withEmptySettings(context) { test(SettingsRepository(context)) }
    }
}
