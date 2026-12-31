package moe.ouom.neriplayer.core.player.lyrics.align

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.insight.PlayingAudio
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAssetStore
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeRuntimeCatalog
import moe.ouom.neriplayer.core.player.karaoke.device.readKaraokeDeviceProfile
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LYRIC_ALIGN_MANIFEST_NAME
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignAssets
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignManifestResult
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignTier
import moe.ouom.neriplayer.core.player.lyrics.align.assets.parseLyricAlignManifest
import moe.ouom.neriplayer.core.player.lyrics.align.engine.OnDeviceLyricAlignEngine
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import moe.ouom.neriplayer.lyrics.align.AlignedLyrics
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * 在设备上走一遍完整链路：载入运行库、解码、听歌、对齐、合并进歌词
 *
 * 模型和歌曲不随仓库分发，需要先把发布目录的文件、歌曲和 songs.json 放进测试应用的 files/lyric-align-e2e，
 * 没有这些文件时跳过。songs.json 是一个数组：
 *
 *     {"audio": "a.mp3", "lines": [{"text": "…", "start": 12.3, "end": 13.1, "words": [[0, 12.3], [5, 12.6]]}]}
 *
 * words 是标准答案：每个词从第几个字符开始，以及唱到它的时间，单位秒。end 是这一行唱完的时间，可以不写；
 * 写了而且模型分得清有没有人在唱时，也检查唱完的时间。
 * 每首歌按有行时间和没有时间戳各对齐一次。再把逐字时间整体推迟，应当量得出晚了多少，
 * 重新校准后回到歌声上。最后换上下一首歌的歌词，应当认出不是同一首
 */
@RunWith(AndroidJUnit4::class)
class LyricAlignDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val source = File(context.filesDir, "lyric-align-e2e")
    private val threads = InstrumentationRegistry.getArguments().getString("threads")?.toInt() ?: 2

    @Test
    fun wordsStartWhenTheyAreSung() = runBlocking {
        val songs = File(source, "songs.json")
        assumeTrue("release files are not on this device", songs.isFile)
        val assets = install()
        val results = File(context.cacheDir, "lyric-align-e2e").apply { deleteRecursively() }
        val scope = CoroutineScope(Dispatchers.Default)
        val report = StringBuilder()
        val errors = ArrayList<Double>()
        val mistaken = ArrayList<String>()
        try {
            val all = songs.readText().let(::JSONArray).objects()
            all.forEachIndexed { index, song ->
                val port = FilePort(assets, File(source, song.getString("audio")))
                val aligner = LyricAligner(
                    port,
                    OnDeviceLyricAlignEngine(context, threads),
                    LyricAlignmentStore(results),
                    LyricChoices(MarkedLyrics(File(results, "recalibrated")), MarkedLyrics(File(results, "kept"))),
                    scope,
                    Dispatchers.IO
                )
                for (timed in listOf(true, false)) {
                    val started = SystemClock.elapsedRealtime()
                    val aligned = aligner.await(Song, song.entries(timed)) { 0L }
                    val took = SystemClock.elapsedRealtime() - started
                    val found = aligned?.let { errorsOf(it, song) }.orEmpty()
                    report.append("${song.getString("audio")} timed=$timed ms=$took ")
                        .append("lines=${aligned?.lyrics.orEmpty().count { !it.words.isNullOrEmpty() }}/${song.lines().size} ")
                        .append("words=${found.size}/${song.wordCount()} median=${found.median()} ")
                        .append("within300ms=${found.share(0.3)}% ")
                        .append("linesWithin1s=${aligned?.let { lineErrorsOf(it, song) }.orEmpty().share(1.0)}% ")
                    val ends = aligned?.let { endErrorsOf(it, song) }.orEmpty()
                    report.append("lineEnds=${ends.size} median=${ends.median()} within300ms=${ends.share(0.3)}%\n")
                    if (assets.scores.voiced && ends.median() >= 0.15) mistaken += "line ends on ${song.getString("audio")} timed=$timed"
                    if (found.isEmpty()) mistaken += "no words on ${song.getString("audio")} timed=$timed"
                    errors += found
                }
                val late = song.lateWordEntries()
                val measured = aligner.measureOffset(Song, late) { 0L }.first { it !is LyricAlignProgress || !it.pending }
                val offset = (measured as? LyricOffsetUpdate.Measured)?.lyricOffsetMs
                if (offset == null || abs(offset - LATE_MS) > MAX_OFFSET_ERROR_MS) mistaken += "offset $measured on ${song.getString("audio")}"
                val before = aligner.await(Song, late) { 0L }
                aligner.recalibrate(Song, late)
                val retimed = aligner.align(Song, late) { 0L }.filterIsInstance<LyricAlignUpdate.Aligned>().first().lyrics
                val recalibrated = errorsOf(retimed, song)
                if (before != null || recalibrated.isEmpty() || recalibrated.median() >= 0.15) mistaken += "recalibrated ${song.getString("audio")}"
                report.append("${song.getString("audio")} late=$LATE_MS measured=$offset ")
                    .append("recalibrated median=${recalibrated.median()} within300ms=${recalibrated.share(0.3)}%\n")
                val other = all[(index + 1) % all.size]
                val rejected = all.size == 1 || aligner.await(Song, other.entries(timed = false)) { 0L } == null
                if (!rejected) mistaken += "${other.getString("audio")} on ${song.getString("audio")}"
                report.append("${song.getString("audio")} rejectsOtherLyrics=$rejected\n")
            }
        } finally {
            scope.cancel()
            File(source, "report.txt").writeText(report.toString())
        }
        assertTrue(report.toString(), errors.isNotEmpty() && errors.median() < 0.15 && mistaken.isEmpty())
    }

    private fun JSONObject.entries(timed: Boolean): List<LyricEntry> {
        val lines = lines()
        return lines.mapIndexed { index, line ->
            val start = if (timed) (line.getDouble("start") * 1_000).toLong() else 0L
            val next = lines.getOrNull(index + 1)?.getDouble("start") ?: (line.getDouble("start") + 5.0)
            LyricEntry(line.getString("text"), start, if (timed) (next * 1_000).toLong() else 0L)
        }
    }

    /** 自带逐字时间、但整首晚了 [LATE_MS] 的歌词 */
    private fun JSONObject.lateWordEntries(): List<LyricEntry> = entries(timed = true).zip(lines()) { entry, line ->
        val starts = line.words()
        val words = starts.mapIndexed { index, (at, start) ->
            val next = starts.getOrNull(index + 1)
            WordTiming(
                startTimeMs = (start * 1_000).toLong() + LATE_MS,
                endTimeMs = (next?.let { (it.second * 1_000).toLong() } ?: entry.endTimeMs) + LATE_MS,
                charCount = (next?.first ?: entry.text.length) - at
            )
        }
        LyricEntry(entry.text, entry.startTimeMs + LATE_MS, entry.endTimeMs + LATE_MS, words)
    }

    /** 对上的每个词与标准答案差多少秒；只比较从同一个字符开始的 */
    private fun errorsOf(aligned: AlignedLyrics, song: JSONObject): List<Double> {
        val lines = song.lines()
        return aligned.lyrics.flatMapIndexed { index, entry ->
            var position = 0
            val starts = entry.words.orEmpty().associate { word ->
                (position to word.startTimeMs / 1_000.0).also { position += word.charCount }
            }
            lines[index].words().mapNotNull { (at, expected) -> starts[at]?.let { abs(it - expected) } }
        }
    }

    /** 每一行出现的时间与标准答案差多少秒，没有逐字时间的行也算 */
    private fun lineErrorsOf(aligned: AlignedLyrics, song: JSONObject): List<Double> =
        aligned.lyrics.zip(song.lines()) { entry, line -> abs(entry.startTimeMs / 1_000.0 - line.getDouble("start")) }

    /** 逐字显示的行唱完的时间与标准答案差多少秒 */
    private fun endErrorsOf(aligned: AlignedLyrics, song: JSONObject): List<Double> =
        aligned.lyrics.zip(song.lines()).mapNotNull { (entry, line) ->
            val heard = entry.words?.lastOrNull()?.takeIf { line.has("end") } ?: return@mapNotNull null
            abs(heard.endTimeMs / 1_000.0 - line.getDouble("end"))
        }

    private fun install(): LyricAlignAssets {
        val abi = checkNotNull(readKaraokeDeviceProfile(context).abi)
        val parsed = parseLyricAlignManifest(File(source, LYRIC_ALIGN_MANIFEST_NAME).readText(), KaraokeRuntimeCatalog.RUNTIME_ID)
        val manifest = (parsed as LyricAlignManifestResult.Usable).manifest
        val store = KaraokeAssetStore(File(context.noBackupFilesDir, "lyric-align-e2e").apply { deleteRecursively() })
        val runtime = store.runtimeArchives(abi, manifest.runtimePackages).first()
        assertTrue(store.installRuntime(File(source, runtime.name), abi))
        return LyricAlignAssets(
            model = File(source, manifest.modelFor(LyricAlignTier.LIGHT).name),
            pronunciation = File(source, manifest.pronunciation.name),
            scores = manifest.scores,
            runtimeDirectory = store.runtimeDirectory(abi),
            abi = abi,
            second = manifest.second?.let { File(source, it.name) }
        )
    }

    private class FilePort(assets: LyricAlignAssets, private val audio: File) : LyricAlignPort {
        override val assets: Flow<LyricAlignAssets?> = flowOf(assets)
        override val installedAssets: Flow<LyricAlignAssets?> = this.assets
        override val alwaysCalibrate: Flow<Boolean> = flowOf(false)
        override val media: Flow<Any?> = flowOf(audio)

        override suspend fun playingAudio(song: SongItem) = PlayingAudio(audio.name, TrackAudio.Local(audio.path))

        override suspend fun fetchAudio(song: SongItem, playing: PlayingAudio): FetchedAudio? = null

        override fun recordingOf(song: SongItem, playing: PlayingAudio): String? = null
    }

    private companion object {
        const val LATE_MS = 700L
        const val MAX_OFFSET_ERROR_MS = 100L
        val Song = SongItem(1L, "song", "artist", "album", 1L, 0L, null)

        fun JSONArray.objects(): List<JSONObject> = List(length(), ::getJSONObject)

        fun JSONObject.lines(): List<JSONObject> = getJSONArray("lines").objects()

        fun JSONObject.words(): List<Pair<Int, Double>> = getJSONArray("words").let { words ->
            List(words.length()) { words.getJSONArray(it).run { getInt(0) to getDouble(1) } }
        }

        fun JSONObject.wordCount(): Int = lines().sumOf { it.words().size }

        fun List<Double>.share(limit: Double): Int = count { it <= limit } * 100 / size.coerceAtLeast(1)

        fun List<Double>.median(): Double = if (isEmpty()) Double.NaN else sorted()[size / 2]
    }
}
