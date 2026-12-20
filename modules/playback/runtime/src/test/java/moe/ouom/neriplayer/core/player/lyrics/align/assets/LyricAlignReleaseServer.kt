package moe.ouom.neriplayer.core.player.lyrics.align.assets

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAssetStore
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeDownloader
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeImportSource
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeRuntimeCatalog
import okhttp3.OkHttpClient
import okio.Buffer
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 假的发布页和安装目录 */
internal class LyricAlignReleaseServer(
    private val root: File,
    catalog: KaraokeRuntimeCatalog = KaraokeRuntimeCatalog("Features: fp asimd atomics")
) : AutoCloseable {
    private val server = MockWebServer()
    val files = HashMap<String, ByteArray>()
    val requested = ArrayList<String>()
    val requestedPaths = ArrayList<String>()
    /** 这个文件只发一半就停住 */
    var stalled: String? = null

    val store = KaraokeAssetStore(File(root, "lyric-align"))
    val runtimes = KaraokeAssetStore(File(root, "karaoke"), catalog)

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths += request.url.encodedPath
                return serve(request.url.pathSegments.last())
            }
        }
        server.start()
    }

    fun installer(abi: String? = ABI, tier: LyricAlignTier = LyricAlignTier.LIGHT) = LyricAlignInstaller(
        store, runtimes, KaraokeDownloader(OkHttpClient()), abi, tier, server.url("/release/").toString(),
        server.url("/karaoke/").toString()
    )

    fun publish(model: ByteArray = MODEL, schema: Int = 1, runtime: ByteArray? = null, second: ByteArray? = null) {
        files["t.pte"] = model
        files["pron.bin"] = PRONUNCIATION
        val packages = if (runtime == null) "" else """"$ABI":${entry("rt.zip", runtime)}""".also { files["rt.zip"] = runtime }
        val checker = if (second == null) "" else ""","second":${entry("c.pte", second)}""".also { files["c.pte"] = second }
        files[LYRIC_ALIGN_MANIFEST_NAME] = (
            """{"schema":$schema,"runtime":{"id":"${KaraokeRuntimeCatalog.RUNTIME_ID}","packages":{$packages}},""" +
                """"models":{"light":${entry("t.pte", model)}},"pronunciation":${entry("pron.bin", PRONUNCIATION)},"symbols":127$checker}"""
            ).toByteArray()
    }

    /** 用户从发布页上存下来的文件 */
    fun picked(vararg names: String) = names.map { name -> source(files.getValue(name)) }

    /** 把这些文件装进一个压缩包 */
    fun pack(vararg names: String, folder: String = ""): KaraokeImportSource {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            names.forEach { name ->
                zip.putNextEntry(ZipEntry(folder + name))
                zip.write(files.getValue(name))
            }
        }
        return source(bytes.toByteArray())
    }

    fun source(bytes: ByteArray) = KaraokeImportSource { bytes.inputStream() }

    /** 卡拉 OK 已经装好了同一份运行库 */
    fun installRuntime() {
        val directory = runtimes.runtimeDirectory(ABI).apply { mkdirs() }
        checkNotNull(runtimes.catalog.librariesFor(ABI)).forEach { File(directory, it.fileName).writeText("x") }
    }

    override fun close() = server.close()

    private fun serve(name: String): MockResponse {
        requested += name
        val body = files[name] ?: return MockResponse(code = 404)
        return MockResponse.Builder()
            .body(Buffer().write(body))
            .apply { if (name == stalled) onResponseBody(SocketEffect.Stall) }
            .build()
    }

    private fun entry(name: String, bytes: ByteArray): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return """{"file":"$name","size":${bytes.size},"sha256":"$hash"}"""
    }

    companion object {
        const val ABI = "arm64-v8a"
        /** 进度每 256 KB 报一次，要够大才看得到中途的进度 */
        val MODEL = ByteArray(700_000) { (it * 31).toByte() }
        val PRONUNCIATION = ByteArray(50_000) { (it * 7).toByte() }
    }
}
