package moe.ouom.neriplayer.platform.recognition

import java.io.IOException
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource
import moe.ouom.neriplayer.platform.playlistimport.match.importTitleCore
import moe.ouom.neriplayer.platform.playlistimport.match.splitImportArtists
import moe.ouom.neriplayer.platform.recognition.clip.RecognitionClip
import moe.ouom.neriplayer.platform.recognition.search.RecognizedSongFinder
import moe.ouom.neriplayer.platform.recognition.search.songLookupTimeout

private const val TAG = "SongRecognizer"

/** 每家只取把握最大的几首，搜索次数才不会跟着翻倍 */
private const val MAX_TRACKS_PER_SOURCE = 3

/** 识别终归可能出错，不显示成百分之百 */
private const val MAX_CONFIDENCE = 99

/** 分开限时：一家卡住时，别家已经认出来的歌照样给用户看 */
private val sourceTimeout = 15.seconds

/**
 * 同时问所有识别来源，把答案换成能播的歌，再按把握排好。
 *
 * 一家没答复不影响其他家；几家都认出同一首时把握会提高。
 */
class SongRecognizer(
    private val sources: List<SongRecognitionSource>,
    private val finder: RecognizedSongFinder
) {
    suspend fun recognize(clip: RecognitionClip): RecognitionOutcome {
        val answers = coroutineScope { sources.map { async { ask(it, clip) } }.awaitAll() }
        val findings = answers.flatMap(Answer::findings)
        val songs = mergeFindings(findings)
        return RecognitionOutcome(
            songs = songs,
            unplayable = findings.map(Finding::track).sortedByDescending(RecognizedTrack::confidence)
                .distinctBy { it.title to it.artist }.takeIf { songs.isEmpty() }.orEmpty(),
            failure = worstOf(answers)
        )
    }

    private suspend fun ask(source: SongRecognitionSource, clip: RecognitionClip): Answer {
        var failure: Answer? = null
        val heard = try {
            answerWithin(sourceTimeout) { source.recognize(clip) }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            failure = failed(source.id, error)
            (error as? RecognitionBusyException)?.found.orEmpty()
        }
        val tracks = heard.sortedByDescending(RecognizedTrack::confidence).take(MAX_TRACKS_PER_SOURCE)
        val located = coroutineScope { tracks.map { async { locate(source.id, it) } }.awaitAll() }
        return Answer(located.flatMap(Answer::findings), worstOf(located + listOfNotNull(failure)))
    }

    /** 搜索没得到答复，和真的没有能播的版本，要分开告诉用户 */
    private suspend fun locate(source: String, track: RecognizedTrack): Answer {
        track.neteaseSong?.let { song ->
            return Answer(listOf(Finding(source, track, song, ImportMatchSource.NETEASE)))
        }
        return try {
            answerWithin(songLookupTimeout) { search(source, track) }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            failed("search for $source", error)
        }
    }

    private suspend fun search(source: String, track: RecognizedTrack): Answer {
        val found = finder.find(track)
        val versions = found.matches.map { Finding(source, track, it.song, it.source, fit = it.score / 100.0) }
        return Answer(versions.ifEmpty { listOf(Finding(source, track)) }, RecognitionFailure.BUSY.takeIf { found.limited })
    }

    /** 等太久也算没得到答复，来源自己的超时也一样；只有整次识别被停掉时才把取消往外传 */
    private suspend fun <T> answerWithin(limit: Duration, ask: suspend () -> T): T = try {
        withTimeout(limit) { ask() }
    } catch (cancellation: CancellationException) {
        currentCoroutineContext().ensureActive()
        throw IOException("No answer in time", cancellation)
    }

    private fun failed(who: String, error: Exception): Answer {
        NPLogger.w(TAG, "$who gave no answer: ${error.javaClass.simpleName} ${error.message}")
        return Answer(failure = if (error is RecognitionBusyException) RecognitionFailure.BUSY else RecognitionFailure.UNAVAILABLE)
    }

    /** 只要有一处被限流就不该再问，别的失败不能把它盖住 */
    private fun worstOf(answers: List<Answer>): RecognitionFailure? =
        answers.mapNotNull(Answer::failure).minByOrNull(RecognitionFailure::ordinal)

    private class Answer(val findings: List<Finding> = emptyList(), val failure: RecognitionFailure? = null)
}

/** 某一家认出的一首歌；[song] 为空表示没找到能播的版本 */
internal class Finding(
    val source: String,
    val track: RecognizedTrack,
    val song: SongItem? = null,
    val platform: ImportMatchSource = ImportMatchSource.NETEASE,
    /** 找来的版本有多像认出的那首歌，0 到 1 */
    val fit: Double = 1.0
) {
    private val title = importTitleCore(track.title)
    private val artists = splitImportArtists(track.artist).toSet()

    /** 几家写歌名的习惯不一样，去掉括号里的备注后相同、并且有共同的歌手就算同一首 */
    fun isSameTrackAs(other: Finding): Boolean = title == other.title && artists.any(other.artists::contains)
}

internal fun mergeFindings(findings: List<Finding>): List<RecognizedSong> = findings
    .mapNotNull { finding ->
        val song = finding.song ?: return@mapNotNull null
        val support = findings.filter { it.source != finding.source && it.isSameTrackAs(finding) }
            .groupBy(Finding::source) { it.track.confidence }
        val certainty = certaintyOf(listOf(finding.track.confidence) + support.values.map(List<Int>::max))
        RecognizedSong(
            song = song,
            platform = finding.platform,
            // 几家都认出来只说明歌认对了，找来的是不是这个版本要另外算
            confidence = (certainty * finding.fit * 100).roundToInt().coerceAtMost(MAX_CONFIDENCE),
            recognizedBy = setOf(finding.source) + support.keys
        )
    }
    .sortedByDescending(RecognizedSong::confidence)
    .distinctBy(RecognizedSong::key)

/** 几家各自独立地听错成同一首歌很难，全都听错的可能性是各家出错可能性的乘积 */
private fun certaintyOf(confidences: List<Int>): Double =
    1 - confidences.fold(1.0) { wrong, confidence -> wrong * (1 - confidence / 100.0) }
