package moe.ouom.neriplayer.data.settings.appearance

import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.config.toThemePreferenceSnapshot
import moe.ouom.neriplayer.data.model.settings.appearance.ThemePreferenceSnapshot
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.settings.IsolatedSettingsDataStore
import moe.ouom.neriplayer.data.settings.SettingsKeys
import moe.ouom.neriplayer.data.testing.InMemorySharedPreferencesRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic

class ThemePreferenceSnapshotCacheTest {
    private val preferences = InMemorySharedPreferencesRegistry()
    private val context = IsolatedSettingsDataStore.context(preferences)

    @Test
    fun `complete theme cache is returned as stored`() {
        preferences[THEME_CACHE].edit()
            .putBoolean("dynamic_color", false)
            .putBoolean("force_dark", true)
            .putBoolean("follow_system_dark", false)
            .commit()

        assertEquals(
            ThemePreferenceSnapshot(dynamicColor = false, forceDark = true, followSystemDark = false),
            readThemePreferenceSnapshotSync(context)
        )
    }

    @Test
    fun `clean ui style survives the startup cache`() {
        preferences[THEME_CACHE].edit()
            .putBoolean("dynamic_color", true)
            .putBoolean("force_dark", false)
            .putBoolean("follow_system_dark", true)
            .putString("ui_style", "clean")
            .commit()

        assertEquals(
            ThemePreferenceSnapshot(uiStyle = UiStyle.Clean),
            readThemePreferenceSnapshotSync(context)
        )
    }

    @Test
    fun `custom font path and name survive startup cache and clear cleanly`() {
        val snapshot = ThemePreferenceSnapshot(
            customFontPath = "/data/user/0/app/files/custom_font/font_1.ttf",
            customFontName = "LXGWWenKai.ttf"
        )
        persistThemePreferenceSnapshot(context, snapshot)

        assertEquals(snapshot, readThemePreferenceSnapshotSync(context))

        persistThemeCustomFont(context, null, null)
        assertEquals(
            ThemePreferenceSnapshot(customFontPath = null, customFontName = null),
            readThemePreferenceSnapshotSync(context)
        )
    }

    @Test
    fun `config restore snapshot conversion preserves local custom font path and name`() {
        val prefs = androidx.datastore.preferences.core.preferencesOf(
            SettingsKeys.DYNAMIC_COLOR to false,
            SettingsKeys.CUSTOM_FONT_PATH to "/data/user/0/app/files/custom_font/font_1.otf",
            SettingsKeys.CUSTOM_FONT_NAME to "SourceHanSerif.otf"
        )

        val snapshot = prefs.toThemePreferenceSnapshot()
        persistThemePreferenceSnapshot(context, snapshot)

        assertEquals(
            ThemePreferenceSnapshot(
                dynamicColor = false,
                customFontPath = "/data/user/0/app/files/custom_font/font_1.otf",
                customFontName = "SourceHanSerif.otf"
            ),
            readThemePreferenceSnapshotSync(context)
        )
    }

    @Test
    fun `partial cache on the main thread returns defaults and warms the cache`() = runTest {
        IsolatedSettingsDataStore.withEmptySettings(
            context,
            seed = {
                it[SettingsKeys.DYNAMIC_COLOR] = false
                it[SettingsKeys.FORCE_DARK] = true
            }
        ) {
            val cache = preferences[THEME_CACHE]
            cache.edit().putBoolean("dynamic_color", true).commit()
            val warmed = CountDownLatch(1)
            cache.registerOnSharedPreferenceChangeListener { _, key ->
                if (key == "follow_system_dark") warmed.countDown()
            }

            // JVM 桩里的 Looper.myLooper() 与 getMainLooper() 都为 null, 等价于主线程
            assertEquals(ThemePreferenceSnapshot(), readThemePreferenceSnapshotSync(context))

            assertTrue(warmed.await(30, TimeUnit.SECONDS))
            assertEquals(
                mapOf("dynamic_color" to false, "force_dark" to true, "follow_system_dark" to true, "ui_style" to "material"),
                cache.snapshot()
            )
        }
    }

    @Test
    fun `main thread warm up keeps an explicit follow system choice`() = runTest {
        IsolatedSettingsDataStore.withEmptySettings(
            context,
            seed = { it[SettingsKeys.FOLLOW_SYSTEM_DARK] = false }
        ) {
            val cache = preferences[THEME_CACHE]
            cache.edit().putBoolean("force_dark", true).commit()
            val warmed = CountDownLatch(1)
            cache.registerOnSharedPreferenceChangeListener { _, key ->
                if (key == "follow_system_dark") warmed.countDown()
            }

            assertEquals(ThemePreferenceSnapshot(), readThemePreferenceSnapshotSync(context))

            assertTrue(warmed.await(30, TimeUnit.SECONDS))
            assertEquals(
                mapOf("force_dark" to false, "dynamic_color" to true, "follow_system_dark" to false, "ui_style" to "material"),
                cache.snapshot()
            )
        }
    }

    @Test
    fun `background read loads explicit settings and persists them`() = runTest {
        IsolatedSettingsDataStore.withEmptySettings(
            context,
            seed = {
                it[SettingsKeys.DYNAMIC_COLOR] = false
                it[SettingsKeys.FORCE_DARK] = true
                it[SettingsKeys.FOLLOW_SYSTEM_DARK] = false
            }
        ) {
            val expected = ThemePreferenceSnapshot(dynamicColor = false, forceDark = true, followSystemDark = false)

            assertEquals(expected, readOffMainThread())
            assertEquals(
                mapOf("dynamic_color" to false, "force_dark" to true, "follow_system_dark" to false, "ui_style" to "material"),
                preferences[THEME_CACHE].snapshot()
            )
        }
    }

    @Test
    fun `background read falls back to theme defaults for unset settings`() = runTest {
        IsolatedSettingsDataStore.withEmptySettings(context) {
            preferences[THEME_CACHE].edit().putBoolean("dynamic_color", false).putBoolean("force_dark", true).commit()

            assertEquals(ThemePreferenceSnapshot(), readOffMainThread())
            assertEquals(
                mapOf("dynamic_color" to true, "force_dark" to false, "follow_system_dark" to true, "ui_style" to "material"),
                preferences[THEME_CACHE].snapshot()
            )
        }
    }

    private fun readOffMainThread(): ThemePreferenceSnapshot {
        return mockStatic(Looper::class.java).use { looper ->
            looper.`when`<Looper> { Looper.myLooper() }.thenReturn(mock(Looper::class.java))
            readThemePreferenceSnapshotSync(context)
        }
    }

    private companion object {
        const val THEME_CACHE = "theme_snapshot_cache"
    }
}
