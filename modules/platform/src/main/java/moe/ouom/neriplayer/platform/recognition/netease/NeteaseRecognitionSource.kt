package moe.ouom.neriplayer.platform.recognition.netease

import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseRiskControlException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseThrottledException
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseAudioMatches
import moe.ouom.neriplayer.platform.recognition.RecognitionBusyException
import moe.ouom.neriplayer.platform.recognition.RecognizedTrack
import moe.ouom.neriplayer.platform.recognition.SongRecognitionSource
import moe.ouom.neriplayer.platform.recognition.clip.RecognitionClip
import moe.ouom.neriplayer.platform.recognition.fingerprint.FINGERPRINT_RATE
import moe.ouom.neriplayer.platform.recognition.fingerprint.NeteaseFingerprint

private const val TAG = "NeteaseRecognition"
private const val TOO_MANY_REQUESTS = 429

/** 接口只认这几档时长；两秒那档很容易认错，不用 */
private val windowSeconds = listOf(15, 12, 9, 6, 4, 3)

/** 几个采样点的舍入误差不该让录音掉到下一档 */
private const val ROUNDING_SECONDS = 0.05

/** 加上复核和算指纹，要在外面给每个来源的时限之内 */
private const val MATCH_TIMEOUT_MS = 8_000L

/** 复核只是旁证，迟迟等不到就不等了，不能把已经认出来的歌也耽误掉 */
private const val CONFIRM_TIMEOUT_MS = 4_000L

/**
 * 网易云听歌识曲。
 *
 * 接口不说有多大把握，于是认出来之后把同一段录音的前一半和后一半各问一次：
 * 真认对的话，两半会指向同一首歌的同一个位置。没认出来就只花一次请求，问得太密会被限流。
 *
 * [matchAudio] 收 Base64 指纹和时长档位，返回接口原文。
 */
class NeteaseRecognitionSource(
    private val matchAudio: suspend (fingerprint: String, seconds: Int) -> String
) : SongRecognitionSource {
    override val id: String = NETEASE_RECOGNITION_ID

    override suspend fun recognize(clip: RecognitionClip): List<RecognizedTrack> {
        val whole = windowSeconds.firstOrNull { it <= clip.seconds + ROUNDING_SECONDS } ?: return emptyList()
        val samples = withContext(Dispatchers.Default) { clip.resampledTo(FINGERPRINT_RATE) }
        // 刚按下时常常还没对准声源，录得比档位长就留最新的一段
        val recent = samples.copyOfRange(maxOf(0, samples.size - whole * FINGERPRINT_RATE), samples.size)
        val found = ask(recent, startSample = 0, seconds = whole, timeoutMs = MATCH_TIMEOUT_MS)
        if (found.matches.isEmpty()) return emptyList()
        val halves = askHalves(recent, whole)
        val tracks = rankNeteaseMatches(found.matches, halves.mapNotNull { it.getOrNull() })
        // 被限流要说出去，好让外面别再问；另一半已经问到的照样算数
        halves.firstNotNullOfOrNull { it.exceptionOrNull() as? RecognitionBusyException }
            ?.let { throw RecognitionBusyException(it, tracks) }
        return tracks
    }

    private suspend fun askHalves(samples: FloatArray, seconds: Int): List<Result<WindowMatches>> {
        val half = windowSeconds.firstOrNull { it <= seconds / 2 } ?: return emptyList()
        val starts = listOf(0, samples.size - half * FINGERPRINT_RATE)
        return coroutineScope {
            starts.map { start -> async { confirming { ask(samples, start, half, CONFIRM_TIMEOUT_MS) } } }.awaitAll()
        }
    }

    /** 只给答复限时：算指纹是本机的事，手机慢的时候不该占掉等答复的时间 */
    private suspend fun ask(samples: FloatArray, startSample: Int, seconds: Int, timeoutMs: Long): WindowMatches {
        val fingerprint = withContext(Dispatchers.Default) {
            val end = minOf(samples.size, startSample + seconds * FINGERPRINT_RATE)
            Base64.getEncoder().encodeToString(NeteaseFingerprint.of(samples.copyOfRange(startSample, end)))
        }
        val answer = try {
            withTimeoutOrNull(timeoutMs) { matchAudio(fingerprint, seconds) } ?: throw IOException("No answer in time")
        } catch (refused: NeteaseApiException) {
            throw if (refused.asksToStop()) RecognitionBusyException(refused) else refused
        }
        return WindowMatches(startSample * 1_000L / FINGERPRINT_RATE, parseNeteaseAudioMatches(answer))
    }

    /** 歌已经认出来了，复核没问成只是少了旁证 */
    private suspend fun confirming(block: suspend () -> WindowMatches): Result<WindowMatches> = try {
        Result.success(block())
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        NPLogger.w(TAG, "confirmation skipped: ${error.javaClass.simpleName} ${error.message}")
        Result.failure(error)
    }
}

/** 限流和风控都是越问越久，这一次不能再问了 */
private fun NeteaseApiException.asksToStop(): Boolean =
    this is NeteaseThrottledException || this is NeteaseRiskControlException || code == TOO_MANY_REQUESTS

const val NETEASE_RECOGNITION_ID = "netease"
