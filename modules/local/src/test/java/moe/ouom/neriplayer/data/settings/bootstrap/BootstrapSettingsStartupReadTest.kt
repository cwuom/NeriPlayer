package moe.ouom.neriplayer.data.settings.bootstrap

import android.os.Looper
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.settings.bootstrap.BootstrapSettingsSnapshot
import moe.ouom.neriplayer.data.model.settings.download.DEFAULT_DOWNLOAD_PARALLELISM
import moe.ouom.neriplayer.data.settings.IsolatedSettingsDataStore
import moe.ouom.neriplayer.data.settings.SettingsKeys
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.dataStore
import moe.ouom.neriplayer.data.settings.setAutoSetting
import moe.ouom.neriplayer.data.testing.InMemorySharedPreferencesRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic

class BootstrapSettingsStartupReadTest {
    private val preferences = InMemorySharedPreferencesRegistry()
    private val context = IsolatedSettingsDataStore.context(preferences)
    private val mirror get() = preferences[BOOTSTRAP_MIRROR]

    @Test
    fun `network endpoints are available to synchronous startup immediately after save`() = runTest {
        IsolatedSettingsDataStore.withEmptySettings(context) {
            context.setAutoSetting(AutoSettingsSchema.network.proxyEndpoint, "http://127.0.0.1:8123")
            context.setAutoSetting(AutoSettingsSchema.network.dohEndpoint, "https://example.org/dns-query")

            val snapshot = readBootstrapSettingsSnapshotSync(context)
            assertEquals("http://127.0.0.1:8123", snapshot.proxyEndpoint)
            assertEquals("https://example.org/dns-query", snapshot.dohEndpoint)
        }
    }

    @Test
    fun `concurrent network saves leave the startup mirror at the committed settings`() = runTest {
        IsolatedSettingsDataStore.withEmptySettings(context) {
            val proxy = AutoSettingsSchema.network.proxyEndpoint
            val dns = AutoSettingsSchema.network.dohEndpoint
            coroutineScope {
                repeat(8) { index ->
                    launch(Dispatchers.IO) {
                        context.setAutoSetting(proxy, "http://localhost:${8100 + index}")
                    }
                    launch(Dispatchers.IO) {
                        context.setAutoSetting(dns, "https://dns$index.example.org/dns-query")
                    }
                }
            }
            assertEquals(
                context.dataStore.data.first().toBootstrapSettingsSnapshot(),
                readBootstrapSettingsSnapshotSync(context)
            )
        }
    }

    @Test
    fun `persisting the same bootstrap snapshot does not submit another editor`() {
        val snapshot = BootstrapSettingsSnapshot(bypassProxy = false, downloadParallelism = 2)
        persistBootstrapSettingsSnapshot(context, snapshot)
        val commits = mirror.commitCount

        persistBootstrapSettingsSnapshot(context, snapshot)

        assertEquals(commits, mirror.commitCount)
        assertFalse(readBootstrapSettingsSnapshotSync(context).bypassProxy)
        assertEquals(2, readBootstrapDownloadParallelism(context))
    }

    @Test
    fun `persisting a previous bootstrap snapshot repairs a later write from another caller`() {
        val snapshot = BootstrapSettingsSnapshot(bypassProxy = false, downloadParallelism = 2)
        persistBootstrapSettingsSnapshot(context, snapshot)
        persistBootstrapSettingsSnapshot(
            context,
            BootstrapSettingsSnapshot(bypassProxy = true, downloadParallelism = 3)
        )
        val commits = mirror.commitCount
        assertTrue(readBootstrapSettingsSnapshotSync(context).bypassProxy)

        persistBootstrapSettingsSnapshot(context, snapshot)

        assertEquals(commits + 1, mirror.commitCount)
        assertFalse(readBootstrapSettingsSnapshotSync(context).bypassProxy)
        assertEquals(2, readBootstrapDownloadParallelism(context))
    }

    @Test
    fun `persisting an unchanged bootstrap snapshot repairs a missing ready marker`() {
        val snapshot = BootstrapSettingsSnapshot(bypassProxy = false, downloadParallelism = 2)
        persistBootstrapSettingsSnapshot(context, snapshot)
        mirror.edit().remove("ready").commit()
        val commits = mirror.commitCount

        persistBootstrapSettingsSnapshot(context, snapshot)

        assertEquals(commits + 1, mirror.commitCount)
        assertTrue(mirror.getBoolean("ready", false))
        assertFalse(readBootstrapSettingsSnapshotSync(context).bypassProxy)
        assertEquals(2, readBootstrapDownloadParallelism(context))
    }

    @Test
    fun `persisting an unchanged bootstrap snapshot restores each missing completeness field`() {
        val snapshot = BootstrapSettingsSnapshot()
        for (missingKey in listOf("download_parallelism", "download_follow_playback_audio_quality")) {
            persistBootstrapSettingsSnapshot(context, snapshot)
            mirror.edit().remove(missingKey).commit()
            val commits = mirror.commitCount

            persistBootstrapSettingsSnapshot(context, snapshot)

            assertEquals(commits + 1, mirror.commitCount)
            assertTrue(mirror.contains("download_parallelism"))
            assertTrue(mirror.contains("download_follow_playback_audio_quality"))
            assertEquals(DEFAULT_DOWNLOAD_PARALLELISM, readBootstrapDownloadParallelism(context))
            assertTrue(readBootstrapSettingsSnapshotSync(context).downloadFollowPlaybackAudioQuality)
        }
    }

    @Test
    fun `complete startup mirror is served without rewriting it`() {
        persistBootstrapSettingsSnapshot(
            context,
            BootstrapSettingsSnapshot(
                bypassProxy = false,
                youtubeEnabled = false,
                downloadDirectoryUri = TREE_URI,
                downloadDirectoryLabel = "Music",
                downloadParallelism = 2
            )
        )
        val commits = mirror.commitCount

        val snapshot = readBootstrapSettingsSnapshotSync(context)

        assertFalse(snapshot.bypassProxy)
        assertFalse(snapshot.youtubeEnabled)
        assertEquals(TREE_URI, snapshot.downloadDirectoryUri)
        assertEquals("Music", snapshot.downloadDirectoryLabel)
        assertEquals(2, snapshot.downloadParallelism)
        assertEquals(commits, mirror.commitCount)
    }

    @Test
    fun `incomplete mirror on the main thread is returned with defaults for missing values`() {
        mirror.edit()
            .putBoolean("ready", true)
            .putBoolean("bypass_proxy", false)
            .putBoolean("prefer_high_refresh_rate", true)
            .commit()

        // JVM 桩里的 Looper.myLooper() 与 getMainLooper() 都为 null, 等价于主线程
        val snapshot = readBootstrapSettingsSnapshotSync(context)

        assertFalse(snapshot.bypassProxy)
        assertTrue(snapshot.youtubeEnabled)
        assertTrue(snapshot.preferHighRefreshRate)
        assertTrue(snapshot.downloadFollowPlaybackAudioQuality)
        assertEquals(DEFAULT_DOWNLOAD_PARALLELISM, snapshot.downloadParallelism)
    }

    @Test
    fun `missing mirror off the main thread is rebuilt from settings`() = runTest {
        IsolatedSettingsDataStore.withEmptySettings(
            context,
            seed = {
                it[SettingsKeys.BYPASS_PROXY] = false
                it[SettingsKeys.DOWNLOAD_DIRECTORY_URI] = TREE_URI
                it[SettingsKeys.DOWNLOAD_DIRECTORY_LABEL] = "Music"
            }
        ) {
            val snapshot = readOffMainThread()

            assertFalse(snapshot.bypassProxy)
            assertTrue(snapshot.youtubeEnabled)
            assertEquals(TREE_URI, snapshot.downloadDirectoryUri)
            assertEquals("Music", snapshot.downloadDirectoryLabel)
            assertEquals(true, mirror.snapshot()["ready"])
            assertEquals(snapshot, readBootstrapSettingsSnapshotSync(context))
        }
    }

    @Test
    fun `incomplete mirror off the main thread is replaced by settings`() = runTest {
        IsolatedSettingsDataStore.withEmptySettings(
            context,
            seed = { it[SettingsKeys.YOUTUBE_ENABLED] = false }
        ) {
            mirror.edit()
                .putBoolean("ready", true)
                .putBoolean("youtube_enabled", true)
                .commit()

            val snapshot = readOffMainThread()

            assertFalse(snapshot.youtubeEnabled)
            assertEquals(false, mirror.snapshot()["youtube_enabled"])
            assertEquals(DEFAULT_DOWNLOAD_PARALLELISM, mirror.snapshot()["download_parallelism"])
            assertEquals(true, mirror.snapshot()["download_follow_playback_audio_quality"])
        }
    }

    @Test
    fun `settings without bootstrap keys map to startup defaults`() {
        val snapshot = emptyPreferences().toBootstrapSettingsSnapshot()

        assertTrue(snapshot.bypassProxy)
        assertTrue(snapshot.youtubeEnabled)
        assertTrue(snapshot.preferHighRefreshRate)
        assertNull(snapshot.downloadDirectoryUri)
        assertNull(snapshot.downloadDirectoryLabel)
        assertTrue(snapshot.downloadFollowPlaybackAudioQuality)
        assertEquals(DEFAULT_DOWNLOAD_PARALLELISM, snapshot.downloadParallelism)
    }

    @Test
    fun `local music only turns youtube off without touching its own switch`() {
        val settings = preferencesOf(SettingsKeys.YOUTUBE_ENABLED to true, SettingsKeys.LOCAL_ONLY_MODE to true)

        assertFalse(settings.toBootstrapSettingsSnapshot().youtubeEnabled)
        assertEquals(true, settings[SettingsKeys.YOUTUBE_ENABLED])
    }

    @Test
    fun `local music only is known at the next start before the settings are read`() {
        assertFalse(readBootstrapSettingsSnapshotSync(context).localOnlyMode)

        persistBootstrapSettingsSnapshot(context, preferencesOf(SettingsKeys.LOCAL_ONLY_MODE to true).toBootstrapSettingsSnapshot())
        assertTrue(readBootstrapSettingsSnapshotSync(context).localOnlyMode)

        persistBootstrapSettingsSnapshot(context, preferencesOf().toBootstrapSettingsSnapshot())
        assertFalse(readBootstrapSettingsSnapshotSync(context).localOnlyMode)
    }

    @Test
    fun `explicit settings map onto the startup snapshot`() {
        val snapshot = preferencesOf(
            SettingsKeys.BYPASS_PROXY to false,
            SettingsKeys.YOUTUBE_ENABLED to false,
            SettingsKeys.PREFER_HIGH_REFRESH_RATE to true,
            SettingsKeys.DOWNLOAD_DIRECTORY_URI to TREE_URI,
            SettingsKeys.DOWNLOAD_DIRECTORY_LABEL to " "
        ).toBootstrapSettingsSnapshot()

        assertFalse(snapshot.bypassProxy)
        assertFalse(snapshot.youtubeEnabled)
        assertTrue(snapshot.preferHighRefreshRate)
        assertEquals(TREE_URI, snapshot.downloadDirectoryUri)
        assertNull(snapshot.downloadDirectoryLabel)
    }

    @Test
    fun `explicit high refresh opt out survives startup mapping and mirror reload`() {
        val snapshot = preferencesOf(
            SettingsKeys.PREFER_HIGH_REFRESH_RATE to false
        ).toBootstrapSettingsSnapshot()
        persistBootstrapSettingsSnapshot(context, snapshot)

        assertFalse(snapshot.preferHighRefreshRate)
        assertFalse(readBootstrapSettingsSnapshotSync(context).preferHighRefreshRate)
    }

    @Test
    fun `legacy mirror without a high refresh key uses the enabled default`() {
        mirror.edit().putBoolean("ready", true).commit()

        assertTrue(readBootstrapSettingsSnapshotSync(context).preferHighRefreshRate)
    }

    @Test
    fun `sanitized keeps meaningful download directory values`() {
        val snapshot = BootstrapSettingsSnapshot(
            downloadDirectoryUri = TREE_URI,
            downloadDirectoryLabel = "Music"
        ).sanitized()

        assertEquals(TREE_URI, snapshot.downloadDirectoryUri)
        assertEquals("Music", snapshot.downloadDirectoryLabel)
    }

    private fun readOffMainThread(): BootstrapSettingsSnapshot {
        return mockStatic(Looper::class.java).use { looper ->
            looper.`when`<Looper> { Looper.myLooper() }.thenReturn(mock(Looper::class.java))
            readBootstrapSettingsSnapshotSync(context)
        }
    }

    private companion object {
        const val BOOTSTRAP_MIRROR = "bootstrap_settings_snapshot"
        const val TREE_URI = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
    }
}
