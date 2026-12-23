package moe.ouom.neriplayer.data.sync.store.state

import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.config.GitHubSyncConfigSnapshot
import moe.ouom.neriplayer.data.model.config.WebDavSyncConfigSnapshot
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.data.sync.store.testing.MemorySyncPreferences
import moe.ouom.neriplayer.data.sync.store.webdav.WebDavStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SyncTargetCheckpointTest {
    @Test
    fun `switching the github repository drops the previous repository checkpoint`() = runTest {
        val github = syncedGitHub()
        val observed = mutableListOf<Long>()
        backgroundScope.launch { github.observeLastCompletedSyncTime().toList(observed) }
        runCurrent()

        github.saveRepository("owner", "other-music")
        runCurrent()

        assertGitHubCheckpointCleared(github)
        assertEquals(listOf(100L, 0L), observed)
    }

    @Test
    fun `saving the same github repository or a new token keeps its checkpoint`() {
        val github = syncedGitHub()

        github.saveRepository(" Owner ", "MUSIC")
        github.saveToken("rotated-token")
        github.restore(github.snapshot().copy(token = "restored-token"))

        assertEquals(40L, github.getLastSyncTime())
        assertEquals("names-a", github.playlistCheckpoint())
        assertEquals("sha-a", github.getLastRemoteSha())
        assertEquals(100L, github.getLastCompletedSyncTime())
    }

    @Test
    fun `restoring another github repository drops the previous repository checkpoint`() {
        val github = syncedGitHub()

        github.restore(github.snapshot().copy(repoName = "other-music"))

        assertGitHubCheckpointCleared(github)
    }

    @Test
    fun `switching the webdav server, path or account drops the previous target checkpoint`() {
        listOf<WebDavStorage.() -> Unit>(
            { saveConfiguration("https://other.example.com/dav", "alice", "secret", "music") },
            { saveConfiguration("https://dav.example.com/dav", "alice", "secret", "other") },
            { saveConfiguration("https://dav.example.com/dav", "bob", "secret", "music") },
            { restore(snapshot().copy(basePath = "other")) }
        ).forEach { switchTarget ->
            val webdav = syncedWebDav()

            webdav.switchTarget()

            assertEquals(0L, webdav.getLastSyncTime())
            assertNull(webdav.getLastRemoteFingerprint())
            assertNull(webdav.playlistCheckpoint())
            assertEquals(0L, webdav.getLastCompletedSyncTime())
        }
    }

    @Test
    fun `saving the same webdav target or a new password keeps its checkpoint`() {
        val webdav = syncedWebDav()

        webdav.saveConfiguration(" https://dav.example.com/dav/ ", "alice", "rotated", "/music/")
        webdav.restore(webdav.snapshot().copy(password = "restored"))

        assertEquals(70L, webdav.getLastSyncTime())
        assertEquals("names-b", webdav.playlistCheckpoint())
        assertEquals("fingerprint-a", webdav.getLastRemoteFingerprint())
        assertEquals(200L, webdav.getLastCompletedSyncTime())
    }

    @Test
    fun `a target that could not be saved is not used by later syncs`() {
        val memory = MemorySyncPreferences()
        val webdav = WebDavStorage(memory.preferences)
        webdav.saveConfiguration("https://dav.example.com/dav", "alice", "secret", "music")
        webdav.saveLastRemoteFingerprint("fingerprint-a")
        webdav.saveLastSyncTime(50L)
        webdav.setAutoSyncEnabled(false)
        val saved = webdav.snapshot()
        val guard = webdav.captureSyncMetadataGuard()

        memory.failNextCommit = true
        assertThrows(IOException::class.java) {
            webdav.saveConfiguration("https://other.example.com/dav", "bob", "other", "elsewhere")
        }

        assertEquals(saved, webdav.snapshot())
        assertEquals("fingerprint-a", webdav.getLastRemoteFingerprint())
        assertEquals(50L, webdav.getLastSyncTime())
        assertFalse(webdav.isAutoSyncEnabled())
        assertEquals(saved, WebDavStorage(memory.restart().preferences).snapshot())
        // 失败前开始的同步仍然作废，不会拿旧快照覆盖
        assertFalse(guard { throw AssertionError("a session captured before the edit cannot publish") })
    }

    @Test
    fun `a first target that could not be saved leaves sync unconfigured`() {
        val memory = MemorySyncPreferences()
        val webdav = WebDavStorage(memory.preferences)
        memory.failNextCommit = true
        assertThrows(IOException::class.java) {
            webdav.saveConfiguration("https://dav.example.com/dav", "alice", "secret", "music")
        }
        assertNull(webdav.getServerUrl())
        assertNull(webdav.getPassword())
    }

    @Test
    fun `a checkpoint kept across an empty restore still belongs only to its original target`() {
        val github = syncedGitHub()
        val webdav = syncedWebDav()
        val webdavTarget = webdav.snapshot()

        github.restore(GitHubSyncConfigSnapshot())
        webdav.restore(WebDavSyncConfigSnapshot())
        github.saveRepository("owner", "music")
        webdav.restore(webdavTarget)

        assertEquals("sha-a", github.getLastRemoteSha())
        assertEquals("fingerprint-a", webdav.getLastRemoteFingerprint())

        github.restore(GitHubSyncConfigSnapshot())
        webdav.restore(WebDavSyncConfigSnapshot())
        github.saveRepository("owner", "other-music")
        webdav.saveConfiguration("https://other.example.com/dav", "alice", "secret", "music")

        assertGitHubCheckpointCleared(github)
        assertEquals(0L, webdav.getLastSyncTime())
        assertNull(webdav.getLastRemoteFingerprint())
        assertEquals(0L, webdav.getLastCompletedSyncTime())
    }

    @Test
    fun `a legacy client switching repositories cannot transfer unknown playlist checkpoints`() {
        val memory = MemorySyncPreferences()
        val github = SecureTokenStorage(memory.preferences)
        github.saveRepository("owner", "a")
        github.savePlaylistCheckpoint("titles")
        memory.preferences.edit()
            .putString("repo_name", "b")
            .putString("sync_checkpoint_target", "5:owner1:b")
            .putString("last_remote_sha", "b")
            .apply()

        assertNull(SecureTokenStorage(memory.restart().preferences).playlistCheckpoint())
    }

    @Test
    fun `a webdav name checkpoint belongs to the account that recorded it`() {
        val memory = MemorySyncPreferences()
        val webdav = WebDavStorage(memory.preferences)
        webdav.saveConfiguration("https://dav.example.com", "alice", "example", "music")
        webdav.savePlaylistCheckpoint("titles")
        memory.preferences.edit().putString("username", "bob").apply()
        assertNull(WebDavStorage(memory.restart().preferences).playlistCheckpoint())
    }

    @Test
    fun `an older client advancing the same github target invalidates old playlist fingerprints`() {
        val memory = MemorySyncPreferences()
        val github = SecureTokenStorage(memory.preferences)
        github.saveRepository("owner", "music")
        github.savePlaylistCheckpoint("names")
        github.saveLastSyncTime(40L)
        assertEquals("names", SecureTokenStorage(memory.restart().preferences).playlistCheckpoint())
        memory.preferences.edit().putLong("last_sync_time", 70L).putString("last_remote_sha", "next").apply()
        assertNull(SecureTokenStorage(memory.restart().preferences).playlistCheckpoint())
    }

    @Test
    fun `a webdav checkpoint survives new syncs but not a legacy update to the same account`() {
        val memory = MemorySyncPreferences()
        val webdav = WebDavStorage(memory.preferences)
        webdav.saveConfiguration("https://dav.example.com", "alice", "example", "music")
        webdav.saveLastSyncTime(10L)
        webdav.savePlaylistCheckpoint("names")
        webdav.saveLastSyncTime(40L)
        assertEquals("names", WebDavStorage(memory.restart().preferences).playlistCheckpoint())
        memory.preferences.edit().putLong("last_sync_time", 70L).putString("last_remote_fingerprint", "next").apply()
        assertNull(WebDavStorage(memory.restart().preferences).playlistCheckpoint())
    }

    @Test
    fun `existing installs attribute their checkpoint to the stored target`() {
        val github = SecureTokenStorage(
            MemorySyncPreferences(
                mapOf("repo_owner" to "owner", "repo_name" to "music", "last_sync_time" to 40L, "last_remote_sha" to "sha-a")
            ).preferences
        )
        val webdav = WebDavStorage(
            MemorySyncPreferences(
                mapOf(
                    "server_url" to "https://dav.example.com/dav", "base_path" to "music", "username" to "alice",
                    "last_sync_time" to 70L, "last_remote_fingerprint" to "fingerprint-a"
                )
            ).preferences
        )

        github.saveRepository("owner", "music")
        webdav.saveConfiguration("https://dav.example.com/dav", "alice", "rotated", "music")
        assertEquals("sha-a", github.getLastRemoteSha())
        assertEquals("fingerprint-a", webdav.getLastRemoteFingerprint())

        github.saveRepository("owner", "other-music")
        webdav.saveConfiguration("https://dav.example.com/dav", "bob", "secret", "music")
        assertGitHubCheckpointCleared(github)
        assertNull(webdav.getLastRemoteFingerprint())
    }

    @Test
    fun `a session captured before the switch cannot restore the old checkpoint`() {
        val github = syncedGitHub()
        val webdav = syncedWebDav()
        val githubGuard = github.captureSyncMetadataGuard()
        val webdavGuard = webdav.captureSyncMetadataGuard()

        github.saveRepository("owner", "other-music")
        webdav.saveConfiguration("https://other.example.com/dav", "alice", "secret", "music")

        assertFalse(githubGuard { github.saveLastRemoteSha("sha-a") })
        assertFalse(webdavGuard { webdav.saveLastRemoteFingerprint("fingerprint-a") })
        assertFalse(githubGuard { github.savePlaylistCheckpoint("late") })
        assertFalse(webdavGuard { webdav.savePlaylistCheckpoint("late") })
        assertNull(webdav.playlistCheckpoint())
        assertGitHubCheckpointCleared(github)
        assertNull(webdav.getLastRemoteFingerprint())
    }

    private fun syncedGitHub(): SecureTokenStorage = SecureTokenStorage(MemorySyncPreferences().preferences).apply {
        restore(GitHubSyncConfigSnapshot(token = "token", repoOwner = "owner", repoName = "music"))
        saveLastSyncTime(40L)
        savePlaylistCheckpoint("names-a")
        saveLastRemoteSha("sha-a")
        saveLastCompletedSyncTime(100L)
    }

    private fun syncedWebDav(): WebDavStorage = WebDavStorage(MemorySyncPreferences().preferences).apply {
        saveConfiguration("https://dav.example.com/dav", "alice", "secret", "music")
        saveLastSyncTime(70L)
        savePlaylistCheckpoint("names-b")
        saveLastRemoteFingerprint("fingerprint-a")
        saveLastCompletedSyncTime(200L)
    }

    private fun assertGitHubCheckpointCleared(github: SecureTokenStorage) {
        assertNull(github.playlistCheckpoint())
        assertEquals(0L, github.getLastSyncTime())
        assertNull(github.getLastRemoteSha())
        assertEquals(0L, github.getLastCompletedSyncTime())
    }
}
