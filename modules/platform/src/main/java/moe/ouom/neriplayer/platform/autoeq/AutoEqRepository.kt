package moe.ouom.neriplayer.platform.autoeq

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import moe.ouom.neriplayer.data.model.playback.effects.AUDIO_EFFECTS_PREAMP_MAX_DB
import moe.ouom.neriplayer.data.model.playback.effects.AUDIO_EFFECTS_PREAMP_MIN_DB
import moe.ouom.neriplayer.data.model.playback.effects.AutoEqImportResult
import moe.ouom.neriplayer.data.model.playback.effects.parseAutoEqText
import moe.ouom.neriplayer.network.http.awaitResponse
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.encodeUtf8

private const val RESULTS = "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results/"
private val refreshInterval = TimeUnit.DAYS.toMillis(7)

class AutoEqRepository(private val client: OkHttpClient, private val directory: File) {
    fun index(): Flow<List<AutoEqEntry>> = load("INDEX.md", 4 * 1024 * 1024) { text ->
        parseAutoEqIndex(text).takeIf { it.isNotEmpty() }
    }

    fun preset(entry: AutoEqEntry): Flow<AutoEqImportResult.Parametric> =
        load(entry.path, 16 * 1024, ::parsePreset)

    /** 先展示可用的缓存。索引和每个预设分别校验，只在使用时请求。 */
    private fun <T : Any> load(path: String, limit: Int, parse: (String) -> T?): Flow<T> = flow {
        val file = File(directory, path.encodeUtf8().sha256().hex())
        val cached = readCache(file, limit, parse)
        if (cached != null) {
            emit(cached.value)
            if (System.currentTimeMillis() - file.lastModified() in 0 until refreshInterval) return@flow
        }

        val updated = try {
            val request = Request.Builder().url(RESULTS + path).apply {
                cached?.etag?.takeIf { it.isNotEmpty() }?.let { header("If-None-Match", it) }
            }.build()
            client.newCall(request).awaitResponse { response ->
                when {
                    response.code == 304 && cached != null -> null
                    response.code != 200 -> throw IOException("AutoEq HTTP " + response.code)
                    response.body.source().request(limit + 1L) -> throw IOException("AutoEq file too large")
                    else -> response.header("ETag").orEmpty() to response.body.string()
                }
            }
        } catch (error: IOException) {
            if (cached != null) return@flow
            throw error
        }
        if (updated == null) {
            file.setLastModified(System.currentTimeMillis())
            return@flow
        }
        val (etag, text) = updated
        val value = parse(text)
        if (value == null) {
            if (cached != null) return@flow
            throw IOException("Invalid AutoEq data")
        }
        writeCache(file, etag, text)
        emit(value)
    }.flowOn(Dispatchers.IO)
}

private data class Cached<T>(val etag: String, val value: T)

// 首行保存 ETag，余下部分是原文。两者一起替换，避免校验到错误的版本。
private fun <T : Any> readCache(file: File, limit: Int, parse: (String) -> T?): Cached<T>? {
    if (!file.isFile || file.length() > limit + 1024L) return null
    return try {
        file.bufferedReader().use { reader ->
            val etag = reader.readLine() ?: return null
            if (etag.any { it !in ' '..'~' }) return null
            parse(reader.readText())?.let { Cached(etag, it) }
        }
    } catch (_: IOException) {
        null
    }
}

private fun writeCache(file: File, etag: String, text: String) {
    try {
        val parent = file.parentFile ?: return
        parent.mkdirs()
        val temp = File.createTempFile("autoeq", ".tmp", parent)
        try {
            temp.writeText("$etag\n$text")
            Files.move(temp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    } catch (_: IOException) {
        // 缓存不可写时，本次下载的有效数据仍可使用。
    }
}

// 手动粘贴允许跳过不支持的频段，在线校正必须能完整还原原始数值。
private val onlineBand = Regex("""Filter \d+: ON \w+ Fc (\S+) Hz Gain (\S+) dB Q (\S+)""")

private fun parsePreset(text: String): AutoEqImportResult.Parametric? {
    val result = parseAutoEqText(text) as? AutoEqImportResult.Parametric ?: return null
    val lines = text.trim().lines().filter { it.isNotBlank() }
    if (!lines.first().startsWith("Preamp:") || !lines.first().endsWith("dB")) return null
    val preamp = lines.first().removePrefix("Preamp:").removeSuffix("dB").trim().toFloatOrNull() ?: return null
    if (preamp !in AUDIO_EFFECTS_PREAMP_MIN_DB..AUDIO_EFFECTS_PREAMP_MAX_DB || preamp != result.preampDb) return null
    if (result.skippedFilters != 0 || lines.size != result.bands.size + 1) return null
    result.bands.forEachIndexed { i, band ->
        val (hz, db, q) = onlineBand.matchEntire(lines[i + 1].trim())?.destructured ?: return null
        if (hz.toFloatOrNull() != band.frequencyHz || db.toFloatOrNull() != band.gainDb || q.toFloatOrNull() != band.q) {
            return null
        }
    }
    return result
}
