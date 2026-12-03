package moe.ouom.neriplayer.core.player.url

import moe.ouom.neriplayer.core.player.testing.locatePlayerProjectFile
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagedLocalPlaybackGateTest {
    @Test
    fun `local playback and fallback paths require the managed completion gate`() {
        val urlSource = locatePlayerProjectFile(
            "app/src/main/java/moe/ouom/neriplayer/core/player/url/" +
                "PlayerManagerUrlExtensions.kt"
        ).readText()
        val localPlayback = urlSource.substringAfter("if (isLocalSong(song)) {")
            .substringBefore("val localResult = checkLocalCache")
        val fallbackSource = locatePlayerProjectFile(
            "app/src/main/java/moe/ouom/neriplayer/core/player/resolver/netease/" +
                "PlayerManagerNeteaseLocalFallback.kt"
        ).readText()
        val prefetchSource = locatePlayerProjectFile(
            "app/src/main/java/moe/ouom/neriplayer/core/player/prefetch/" +
                "GenericUrlPrefetchOwner.kt"
        ).readText()
        val prefetchPortSource = locatePlayerProjectFile(
            "app/src/main/java/moe/ouom/neriplayer/core/player/prefetch/" +
                "PlayerManagerGenericUrlPrefetchPort.kt"
        ).readText()

        assertTrue(urlSource.contains("resolvePermittedLocalPlayback("))
        assertTrue(urlSource.contains("resolvePermittedLocalPlaybackWithRetry("))
        assertTrue(urlSource.contains("resolveIndexedLocalPlaybackWithRetry(context, song)"))
        assertTrue(urlSource.contains("shouldRetryLocalPlaybackResolution"))
        assertTrue(
            localPlayback.contains("localResolution is LocalPlaybackReferenceResolution.Missing")
        )
        assertTrue(urlSource.contains("resolveIndexedLocalPlaybackReference(context, song)"))
        assertTrue(urlSource.contains("remote fallback is blocked"))
        assertTrue(
            urlSource.indexOf("val localResult = checkLocalCache(song, sideEffects)") <
                urlSource.indexOf("shouldUseDirectStreamShortcut(")
        )
        assertTrue(fallbackSource.contains("internal suspend fun PlayerManager.tryResolveNeteaseMatchedLocalSource"))
        assertTrue(fallbackSource.contains("resolvePermittedLocalPlaybackUri("))
        assertTrue(urlSource.contains("genericUrlPrefetch.consume(cacheKey, song)"))
        assertTrue(prefetchSource.contains("port.resolveNeteaseMatchedLocalSource(song)"))
        assertTrue(prefetchPortSource.contains("tryResolveNeteaseMatchedLocalSource(song)"))

        val referencesSource = locatePlayerProjectFile(
            "app/src/main/java/moe/ouom/neriplayer/core/player/download/ownership/" +
                "AudioDownloadReferenceRegistry.kt"
        ).readText()
        val playbackSource = locatePlayerProjectFile(
            "app/src/main/java/moe/ouom/neriplayer/core/player/download/playback/" +
                "AudioDownloadPlaybackCoordinator.kt"
        ).readText()
        assertTrue(playbackSource.contains("peekPendingDownloadedAudio(song)"))
        assertTrue(playbackSource.contains("metadataForAudioEntry(snapshot,"))
        val localUriBody = playbackSource.substringAfter("fun getLocalPlaybackUri")
            .substringBefore("suspend fun resolvePermittedLocalPlaybackUri")
        val indexedLookupBody = playbackSource.substringAfter("fun mayHaveIndexedLocalDownload")
            .substringBefore("fun hasLocalDownload")
        val clearCompletedReferenceBody = referencesSource
            .substringAfter("internal fun clearCompletedAudioReference(")
            .substringBefore("internal fun clearPartialSidecarReferences(")
        assertTrue(localUriBody.contains("resolveRecentlyCommittedAudioReference("))
        assertTrue(indexedLookupBody.contains("peekCompletedAudioReference(song)"))
        assertTrue(
            clearCompletedReferenceBody.contains(
                "completedAudioReferenceRegistry.clearCompletedAudioReference"
            )
        )
    }

    @Test
    fun `migration file-not-found recovery invalidates stale bridge before refresh`() {
        val listenerSource = locatePlayerProjectFile(
            "app/src/main/java/moe/ouom/neriplayer/core/player/lifecycle/engine/" +
                "PlaybackPlayerListener.kt"
        ).readText()
        val errorBody = locatePlayerProjectFile(
            "app/src/main/java/moe/ouom/neriplayer/core/player/lifecycle/engine/" +
                "PlaybackPlayerErrorHandling.kt"
        ).readText().substringAfter("internal fun PlayerManager.handlePlayerError")

        assertTrue(
            listenerSource.contains(
                "override fun onPlayerError(error: PlaybackException) = manager.handlePlayerError(error)"
            )
        )
        assertTrue(errorBody.contains("invalidateCompletedAudioReference"))
        assertTrue(errorBody.contains("shouldRecoverMissingLocalPlayback"))
        assertTrue(errorBody.contains("currentUrl = currentUrl"))
        assertTrue(errorBody.contains("allowLocalSongRecovery = failure.isLocalFileMissingRecovery"))
        assertTrue(
            Regex("!failure\\.isLocalFileMissingRecovery &&\\n\\s+failure\\.shouldResumeAfterRecovery")
                .containsMatchIn(errorBody)
        )
    }

    @Test
    fun `catalog ready miss still probes the durable snapshot before NotIndexed`() {
        val playbackSource = locatePlayerProjectFile(
            "app/src/main/java/moe/ouom/neriplayer/core/player/download/playback/" +
                "AudioDownloadPlaybackCoordinator.kt"
        ).readText()
        val indexedLookupBody = playbackSource.substringAfter(
            "fun mayHaveIndexedLocalDownload"
        ).substringBefore("fun hasLocalDownload")
        val durableLookupBody = playbackSource.substringAfter(
            "private fun findDurableCachedManagedAudio"
        ).substringBefore("private fun canUseReadableManagedAudioForPlayback")
        val durableProbeIndex = indexedLookupBody.indexOf(
            "findDurableCachedManagedAudio("
        )
        val catalogReadyIndex = indexedLookupBody.indexOf(
            "val catalogReady = GlobalDownloadManager.isDownloadedSongCatalogReady()"
        )
        assertTrue("durable snapshot lookup must be present", durableProbeIndex >= 0)
        assertTrue(
            "catalogReady state must gate one durable lookup",
            catalogReadyIndex >= 0 && durableProbeIndex > catalogReadyIndex
        )
        assertTrue(indexedLookupBody.contains("restorePersisted = catalogReady"))
        assertTrue(durableLookupBody.contains("restorePersisted = restorePersisted"))
        assertTrue(durableLookupBody.contains("cachedDownloadLibrarySnapshot"))
        assertTrue(!durableLookupBody.contains("scanLocalFiles"))

        val indexedPlaybackBody = playbackSource.substringAfter(
            "internal fun resolveIndexedLocalPlaybackReference"
        ).substringBefore("private fun isRecentManagedPlaybackReference")
        assertTrue(indexedPlaybackBody.contains("durableCachedAudio?.audio"))
        assertTrue(indexedPlaybackBody.contains("restorePersisted = false"))
    }

}
