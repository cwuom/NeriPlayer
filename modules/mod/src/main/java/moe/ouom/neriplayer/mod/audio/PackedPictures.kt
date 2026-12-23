package moe.ouom.neriplayer.mod.audio

import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.store.InstalledMod
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * 模组放在自己包里的图片，页面和弹窗里直接写路径，例如 `assets/cover.png`
 *
 * 交给图片加载的是一个只在应用内部有意义的地址，请求到了 [ModMedia] 就从包里读，不会联网。
 * 地址里带着内容的摘要，更新以后不会还显示旧的那张。这样的地址只由应用自己拼，模组写出来的不会被接受
 */
internal object PackedPictures {
    private const val HOST = "mod-files.invalid"
    private const val DIGEST_CHARS = 16
    private const val LOAD_WAIT_MILLIS = 5_000L

    /** 和 `neri.assets.bytes` 一次能读的一样多 */
    const val MAX_BYTES = 4 * 1024 * 1024

    private val types = mapOf(
        "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "webp" to "image/webp", "gif" to "image/gif", "avif" to "image/avif"
    )

    /** [written] 不是这个模组包里的图片时为空 */
    fun addressOf(mod: InstalledMod, written: String): String? {
        val path = PackPaths.clean(written)
        if (PackPaths.extension(path) !in types || path !in mod.files) return null
        return HttpUrl.Builder().scheme("https").host(HOST).addPathSegment(mod.id).addPathSegment(mod.sha256.take(DIGEST_CHARS))
            .apply { path.split('/').forEach(::addPathSegment) }.build().toString()
    }

    fun isAddress(url: HttpUrl): Boolean = url.host == HOST

    fun answer(request: Request, manager: ModManager): Response {
        val segments = request.url.pathSegments
        val path = segments.drop(2).joinToString("/")
        val type = types[PackPaths.extension(path)]?.toMediaTypeOrNull() ?: throw IOException("not a picture: $path")
        val bytes = runBlocking {
            // 冷启动时界面可能比模组索引先到
            withTimeoutOrNull(LOAD_WAIT_MILLIS) { manager.awaitLoaded() }
            manager.file(segments.first(), path)
        } ?: throw IOException("there is no file '$path' in this mod")
        if (bytes.size > MAX_BYTES) {
            manager.logs.append(segments.first(), 'w', "'$path' was not shown: a picture may have at most ${MAX_BYTES / 1024 / 1024} MB")
            throw IOException("'$path' is too large")
        }
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(bytes.toResponseBody(type)).build()
    }
}
