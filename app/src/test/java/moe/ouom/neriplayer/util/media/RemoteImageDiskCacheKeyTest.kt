package moe.ouom.neriplayer.util.media

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.playback.visual.nowPlayingBlurImageCacheKey
import moe.ouom.neriplayer.ui.playback.visual.nowPlayingBlurImageRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class RemoteImageDiskCacheKeyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val remote = "https://p1.music.126.net/a.jpg"
    private val content = "content://media/external/images/media/1"
    private val local = "/storage/emulated/0/Music/a.jpg"

    @Test
    fun `remote sources share the URL disk entry while local sources keep their versioned key`() {
        assertNull(imageDiskCacheKey(remote, "surface"))
        assertNull(imageDiskCacheKey(" HTTP://p1.music.126.net/a.jpg ", "surface"))
        assertEquals("surface", imageDiskCacheKey(content, "surface"))
        assertEquals("surface", imageDiskCacheKey(local, "surface"))
        assertEquals("surface", imageDiskCacheKey(null, "surface"))
    }

    @Test
    fun `cover requests keep per surface memory keys but download remote bytes under the URL`() {
        val requests = listOf(
            offlineCachedImageRequest(context, remote, sizePx = 980, offlineMode = false, cacheKey = " cover|v1 "),
            fastScrollableImageRequest(context, remote, offlineMode = false, cacheKey = "cover|v1")
        )
        for (request in requests) {
            assertEquals("cover|v1", request.memoryCacheKey?.key)
            assertNull(request.diskCacheKey)
        }

        val localRequests = listOf(
            offlineCachedImageRequest(context, content, sizePx = 980, offlineMode = false, cacheKey = "cover|v1"),
            fastScrollableImageRequest(context, local, offlineMode = false, cacheKey = "cover|v1")
        )
        for (request in localRequests) {
            assertEquals("cover|v1", request.memoryCacheKey?.key)
            assertEquals("cover|v1", request.diskCacheKey)
        }
        val unkeyed = offlineCachedImageRequest(context, remote, offlineMode = false, cacheKey = " ")
        assertNull(unkeyed.memoryCacheKey)
        assertNull(unkeyed.diskCacheKey)
    }

    @Test
    fun `blur backdrop reuses the remote cover bytes even when offline`() {
        val blurKey = nowPlayingBlurImageCacheKey(remote, null, "revision")
        val remoteRequest = nowPlayingBlurImageRequest(context, remote, null, 640, "revision", true).build()
        assertEquals(blurKey, remoteRequest.memoryCacheKey?.key)
        assertNull(remoteRequest.diskCacheKey)

        val localKey = nowPlayingBlurImageCacheKey(content, null, "revision")
        val localRequest = nowPlayingBlurImageRequest(context, content, null, 640, "revision", true).build()
        assertEquals(localKey, localRequest.memoryCacheKey?.key)
        assertEquals(localKey, localRequest.diskCacheKey)
    }
}
