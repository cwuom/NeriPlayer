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
        assertNull(imageDiskCacheKey(remote, "surface", offlineMode = false))
        assertNull(imageDiskCacheKey(" HTTP://p1.music.126.net/a.jpg ", "surface", offlineMode = false))
        for (offline in listOf(false, true)) {
            assertEquals("surface", imageDiskCacheKey(content, "surface", offline))
            assertEquals("surface", imageDiskCacheKey(local, "surface", offline))
            assertEquals("surface", imageDiskCacheKey(null, "surface", offline))
        }
    }

    @Test
    fun `offline remote covers read the legacy surface key that embeds their URL`() {
        val surfaceKey = "netease:42|data=$remote"
        assertEquals(surfaceKey, imageDiskCacheKey(remote, surfaceKey, offlineMode = true))
        assertEquals(surfaceKey, imageDiskCacheKey(" $remote ", surfaceKey, offlineMode = true))
        assertNull(imageDiskCacheKey(remote, surfaceKey, offlineMode = false))
        // 缓存层取不回 URL 的键无法回退到 URL 条目，离线仍直接读 URL
        assertNull(imageDiskCacheKey(remote, "surface", offlineMode = true))
        assertNull(imageDiskCacheKey(remote, "surface:$remote", offlineMode = true))
        assertNull(imageDiskCacheKey(remote, "netease:42|data=${remote}b", offlineMode = true))

        val requests = listOf(
            offlineCachedImageRequest(context, remote, sizePx = 980, offlineMode = true, cacheKey = surfaceKey),
            fastScrollableImageRequest(context, remote, offlineMode = true, cacheKey = surfaceKey)
        )
        for (request in requests) {
            assertEquals(surfaceKey, request.memoryCacheKey?.key)
            assertEquals(surfaceKey, request.diskCacheKey)
        }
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
    fun `blur backdrop shares the URL entry online and reads its legacy key offline`() {
        val blurKey = nowPlayingBlurImageCacheKey(remote, null, "revision")
        val onlineRequest = nowPlayingBlurImageRequest(context, remote, null, 640, "revision", false).build()
        assertEquals(blurKey, onlineRequest.memoryCacheKey?.key)
        assertNull(onlineRequest.diskCacheKey)
        val offlineRequest = nowPlayingBlurImageRequest(context, remote, null, 640, "revision", true).build()
        assertEquals(blurKey, offlineRequest.memoryCacheKey?.key)
        assertEquals(blurKey, offlineRequest.diskCacheKey)

        val localKey = nowPlayingBlurImageCacheKey(content, null, "revision")
        val localRequest = nowPlayingBlurImageRequest(context, content, null, 640, "revision", true).build()
        assertEquals(localKey, localRequest.memoryCacheKey?.key)
        assertEquals(localKey, localRequest.diskCacheKey)
    }
}
