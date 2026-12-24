package moe.ouom.neriplayer.ui.screen

import android.app.Application
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.material3.SnackbarHostState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.screen.nowplaying.edit.EditSongBaseline
import moe.ouom.neriplayer.ui.screen.nowplaying.edit.EditSongCoverPicks
import moe.ouom.neriplayer.ui.screen.nowplaying.edit.NowPlayingSongEditOwner
import moe.ouom.neriplayer.ui.screen.nowplaying.edit.NowPlayingSongEditPlaybackPort
import moe.ouom.neriplayer.ui.screen.nowplaying.edit.SongEditLyricsWrite
import moe.ouom.neriplayer.ui.viewmodel.NowPlayingViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EditSongCoverPicksTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val covers = File(context.filesDir, "custom_song_covers")
    private val song = SongItem(8L, "Current", "Artist", "Album", 2L, 60_000L, null)

    // 别的歌正在用的封面，和这次编辑无关
    private lateinit var usedElsewhere: File

    @Before
    fun setUp() {
        covers.mkdirs()
        usedElsewhere = File(covers, "7_1_other.png").apply { writeText("cover") }
    }

    @After
    fun tearDown() {
        covers.deleteRecursively()
    }

    @Test
    fun `closing the editor deletes every pick that was never saved`() = runBlocking {
        lateinit var picked: List<File>
        coroutineScope {
            val picks = EditSongCoverPicks(cleanupScope = this)
            picked = List(2) { picks.pick() }
            assertTrue(picked.all(File::isFile))

            picks.deleteUnsaved()
        }

        assertTrue(picked.none(File::exists))
        assertTrue(usedElsewhere.isFile)
    }

    @Test
    fun `a pick handed to the save stays even when the save did not finish`() = runBlocking {
        lateinit var replaced: File
        lateinit var submitted: File
        coroutineScope {
            val picks = EditSongCoverPicks(cleanupScope = this)
            replaced = picks.pick()
            submitted = picks.pick()

            // 用户可能改写过地址框里的写法，指向的仍是同一份文件
            picks.keepSubmitted(" ${submitted.absolutePath} ")
            picks.deleteUnsaved()
        }

        assertFalse(replaced.exists())
        assertTrue(submitted.isFile)
        assertTrue(usedElsewhere.isFile)
    }

    @Test
    fun `saving the editor keeps the chosen cover and removes the one it replaced`() = runBlocking {
        val owner = NowPlayingSongEditOwner(
            initialSong = song,
            initialCoverUrl = "",
            initialBaseline = EditSongBaseline("Current", "Artist", "", null, null, null),
            scope = CoroutineScope(Dispatchers.Unconfined),
            onSavingChanged = {},
            playbackPort = NoPlaybackPort
        )
        val replaced = owner.pick()
        val saved = owner.pick()
        val viewModel = Mockito.mock(NowPlayingViewModel::class.java) { invocation ->
            if (invocation.method.name == "updateSongInfo") true else Mockito.RETURNS_DEFAULTS.answer(invocation)
        }

        owner.saveEditedSongInfo(
            song = song,
            viewModel = viewModel,
            writeLocalMetadata = false,
            snackbarHostState = SnackbarHostState(),
            resources = Mockito.mock(Resources::class.java),
            onSaved = owner::dispose
        )

        withTimeout(10_000L) { while (replaced.exists()) delay(10L) }
        assertTrue(saved.isFile)
        assertEquals(setOf(saved.name, usedElsewhere.name), covers.list().orEmpty().toSet())
    }

    private suspend fun EditSongCoverPicks.pick(): File =
        requireNotNull(importFrom(context, song, picture())).toFile()

    private suspend fun NowPlayingSongEditOwner.pick(): File {
        val previous = coverUrlState.value
        importCover(context, song, picture(), SnackbarHostState(), Mockito.mock(Resources::class.java))
        withTimeout(10_000L) { while (coverUrlState.value == previous || isCoverImportingState.value) delay(10L) }
        return Uri.parse(coverUrlState.value).toFile()
    }

    private fun Uri.toFile() = File(requireNotNull(path))

    private fun picture(): Uri = Uri.fromFile(
        temporaryFolder.newFile().also { file ->
            file.outputStream().use { output ->
                Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, output)
            }
        }
    )

    private object NoPlaybackPort : NowPlayingSongEditPlaybackPort {
        override fun currentSong(): SongItem? = null
        override suspend fun saveLyrics(write: SongEditLyricsWrite): Boolean = true
    }
}
