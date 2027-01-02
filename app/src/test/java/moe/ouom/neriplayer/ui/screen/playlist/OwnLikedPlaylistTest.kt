package moe.ouom.neriplayer.ui.screen.playlist

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.netease.collection.NeteaseCollectionHeader
import moe.ouom.neriplayer.ui.component.song.FavoriteHeartLook
import moe.ouom.neriplayer.ui.component.song.LocalFavoriteHeartLook
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class OwnLikedPlaylistTest {
    @get:Rule val compose = createComposeRule()
    private var look by mutableStateOf(FavoriteHeartLook())
    private var header by mutableStateOf<NeteaseCollectionHeader?>(null)
    private var offline by mutableStateOf(false)
    private var account: Long? = 9L
    private var requests = 0
    private var own = false

    @Test
    fun `without the likes the account is asked once to tell whose playlist it is`() {
        // 先读到缓存，再等来网易云的回复，只问一次
        show(liked(owner = null))
        expect(own = true, requests = 1)
        compose.runOnIdle { header = liked(owner = 8L) }
        expect(own = false, requests = 1)
        compose.runOnIdle { header = liked(owner = 9L) }
        expect(own = true, requests = 1)
    }

    @Test
    fun `nobody signed in means no playlist is the own one`() {
        account = 0L
        show(liked(owner = 8L))
        expect(own = false, requests = 1)
    }

    @Test
    fun `an account that could not be read leaves the playlist without hearts`() {
        account = null
        show(liked(owner = 8L))
        expect(own = true, requests = 1)
    }

    @Test
    fun `the account is not asked when it is known or makes no difference`() {
        show(liked(owner = 0L))
        expect(own = false, requests = 0)

        compose.runOnIdle { look = FavoriteHeartLook(neteaseAccount = 9L); header = liked(owner = 8L) }
        expect(own = false, requests = 0)

        compose.runOnIdle { look = FavoriteHeartLook(enabled = false) }
        expect(own = true, requests = 0)
    }

    @Test
    fun `offline the account is asked only after the connection is back`() {
        offline = true
        show(liked(owner = 8L))
        expect(own = true, requests = 0)

        compose.runOnIdle { offline = false }
        expect(own = false, requests = 1)
    }

    private fun show(first: NeteaseCollectionHeader) {
        header = first
        compose.setContent {
            CompositionLocalProvider(LocalFavoriteHeartLook provides look) {
                own = rememberIsOwnLikedPlaylist(header, offline) { requests++; account }
            }
        }
    }

    private fun expect(own: Boolean, requests: Int) = compose.runOnIdle {
        assertEquals(own, this.own)
        assertEquals(requests, this.requests)
    }

    private fun liked(owner: Long?) = NeteaseCollectionHeader(
        id = 12L, isAlbum = false, name = "小明喜欢的音乐", coverUrl = "", playCount = 0L, trackCount = 0, likedSongsOf = owner
    )
}
