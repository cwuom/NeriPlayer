package moe.ouom.neriplayer.ui.screen.playlist.curation

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.testing.startTestContainer
import moe.ouom.neriplayer.ui.screen.playlist.completion.cloudSong
import moe.ouom.neriplayer.ui.screen.tab.home.PlaylistHostTestApplication
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = PlaylistHostTestApplication::class)
class LocalFilesCurationEntryTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `artist and ranking pages offer only file management when a local file is present`() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        startTestContainer(application)
        val tracks = mutableStateOf(listOf(cloudSong(1)))
        compose.setContent { MaterialTheme { LocalFilesCurationEntry(tracks.value) } }
        val files = compose.onNodeWithContentDescription(application.getString(R.string.local_curation_title))
        val completion = compose.onNodeWithContentDescription(application.getString(R.string.song_completion_title))
        files.assertDoesNotExist()
        completion.assertDoesNotExist()

        val file = cloudSong(2).copy(mediaUri = "file:///music/a.mp3", channelId = ListenTogetherChannels.LOCAL)
        compose.runOnIdle { tracks.value = tracks.value + file }
        files.assertExists()
        completion.assertDoesNotExist()
    }
}
