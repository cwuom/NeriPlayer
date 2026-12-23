package moe.ouom.neriplayer.data.backup

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.data.history.PlayHistoryRepository
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepositoryTestSupport
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.playlist.DISPLAY_ORDER_SONG_ORDER_VERSION
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.stats.PlaybackStatsRepository
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class BackupSystemPlaylistNameTest : LocalPlaylistRepositoryTestSupport() {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val originalLocale = Locale.getDefault()
    private val originalLanguage = LanguageManager.getCurrentLanguage(context)

    @After
    fun restoreLanguage() {
        LanguageManager.setLanguage(context, originalLanguage)
        Locale.setDefault(originalLocale)
    }

    @Test
    fun `a playlist that shares its name with the favorites is restored on its own`() = runBlocking {
        LanguageManager.setLanguage(context, LanguageManager.Language.CHINESE_TRADITIONAL)
        val name = FavoritesPlaylist.currentName(context)
        val playlists = playlistsWith(favorites(name))

        import(playlists, """{"id":9,"name":"$name","songs":[$SONG]}""")

        val (system, others) = playlists.playlists.value.partition { it.id == FavoritesPlaylist.SYSTEM_ID }
        assertEquals(listOf(1L), system.single().songs.map { it.id })
        assertEquals(listOf(3L), others.single().songs.map { it.id })
    }

    @Test
    fun `favorites backed up in another language return to the favorites`() = runBlocking {
        LanguageManager.setLanguage(context, LanguageManager.Language.JAPANESE)
        val playlists = playlistsWith(favorites(FavoritesPlaylist.currentName(context)))

        import(playlists, """{"id":${FavoritesPlaylist.SYSTEM_ID},"name":"我喜欢的音乐","songs":[$SONG]}""")

        assertEquals(setOf(1L, 3L), playlists.playlists.value.single().songs.map { it.id }.toSet())
    }

    private fun favorites(name: String) = LocalPlaylist(
        id = FavoritesPlaylist.SYSTEM_ID, name = name, songs = mutableListOf(remoteNeteaseSong(1)),
        songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
    )

    private fun playlistsWith(vararg playlists: LocalPlaylist): LocalPlaylistRepository {
        val file = File(tempFolder.root, "playlists.json").apply { writeText(Gson().toJson(playlists)) }
        return LocalPlaylistRepository.createForTest(context, file)
    }

    private suspend fun import(playlists: LocalPlaylistRepository, playlistJson: String) {
        val uri = Uri.parse("content://backup/test.json")
        shadowOf(context.contentResolver).registerInputStream(
            uri, ByteArrayInputStream("""{"version":"2.3","playlists":[$playlistJson]}""".toByteArray())
        )
        val storage = mock(SecureTokenStorage::class.java)
        val counter = AtomicLong()
        `when`(storage.setLyricOverridesIfMutationVersion(anyLong(), anyList())).thenReturn(true)
        `when`(storage.nextSyncCausalTokens(anyInt())).thenAnswer { invocation ->
            List(invocation.getArgument<Int>(0)) { SyncCausalToken("backup-device", counter.incrementAndGet()) }
        }
        val history = mock(PlayHistoryRepository::class.java)
        val stats = mock(PlaybackStatsRepository::class.java)
        `when`(history.awaitInitialized()).thenReturn(true)
        `when`(stats.awaitInitialized()).thenReturn(true)

        BackupManager(
            context,
            playlistRepository = { playlists },
            historyRepository = { history },
            playbackStatsRepository = { stats },
            storageFactory = { storage }
        ).importPlaylists(uri).getOrThrow()
    }

    private companion object {
        const val SONG = """{"id":3,"name":"restored","artist":"artist","album":"netease","albumId":1}"""
    }
}
