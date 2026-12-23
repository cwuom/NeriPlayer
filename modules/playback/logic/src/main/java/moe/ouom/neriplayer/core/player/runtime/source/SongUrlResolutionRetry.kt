package moe.ouom.neriplayer.core.player.runtime.source

import kotlinx.coroutines.delay
import moe.ouom.neriplayer.data.model.extension.ModUrlRequest
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import kotlin.time.Duration.Companion.milliseconds

const val SONG_URL_RESOLUTION_RETRY_COUNT = 5
private const val SONG_URL_RESOLUTION_RETRY_DELAY_MS = 250L

/** 一轮解析失败的类别，决定之后还值不值得重试 */
enum class SongUrlFailureKind(internal val maxRetries: Int) {
    /** 异常、HTTP 错误或无法识别的应答，下一轮可能就好了 */
    TRANSIENT(SONG_URL_RESOLUTION_RETRY_COUNT),

    /** 服务端应答了却没给地址，可能是风控之类的瞬时情况，只再试一次 */
    UNCONFIRMED(1),

    /** 服务端明确无版权或已下架，换几轮结果都一样 */
    DEFINITIVE(0)
}

/**
 * 一次解析的重试预算：平台解析每轮失败时上报类别，重试器据此决定还试不试，
 * 解析结束后调用方还能读出最后上报的类别。只在一次解析的协程里顺序使用
 *
 * [modRequest] 是这次解析要告诉模组的情况，[limit] 是来源说的放不了的原因
 */
class SongUrlRetryBudget(
    val maxRetries: Int = SONG_URL_RESOLUTION_RETRY_COUNT,
    val modRequest: ModUrlRequest = ModUrlRequest()
) {
    init {
        require(maxRetries >= 0) { "maxRetries must not be negative" }
    }

    var lastFailureKind: SongUrlFailureKind? = null
        private set

    var limit: PlaybackLimit? = null

    /** 记下这一轮的失败类别，返回第 [retryNumber] 次重试是否还会发生 */
    fun recordFailure(kind: SongUrlFailureKind, retryNumber: Int): Boolean {
        lastFailureKind = kind
        return allowsRetry(retryNumber)
    }

    /** 没上报类别的失败按瞬时失败处理，保持原有的重试次数 */
    fun allowsRetry(retryNumber: Int): Boolean =
        retryNumber <= minOf(maxRetries, (lastFailureKind ?: SongUrlFailureKind.TRANSIENT).maxRetries)
}

suspend fun retrySongUrlResolution(
    retryCount: Int = SONG_URL_RESOLUTION_RETRY_COUNT,
    delayBeforeRetry: suspend (retryNumber: Int) -> Unit = { retryNumber ->
        delay((SONG_URL_RESOLUTION_RETRY_DELAY_MS * retryNumber).milliseconds)
    },
    shouldRetry: (retryNumber: Int) -> Boolean = { true },
    resolveAttempt: suspend (attempt: Int) -> SongUrlResult
): SongUrlResult {
    require(retryCount >= 0) { "retryCount must not be negative" }

    var result = resolveAttempt(0)
    repeat(retryCount) { retryIndex ->
        val retryNumber = retryIndex + 1
        if (result !is SongUrlResult.Failure || !shouldRetry(retryNumber)) return result
        delayBeforeRetry(retryNumber)
        result = resolveAttempt(retryNumber)
    }
    return result
}

suspend fun resolveSongUrlOrWaitForAuthoritativeStream(
    shouldWaitForAuthoritativeStream: () -> Boolean,
    resolve: suspend () -> SongUrlResult
): SongUrlResult {
    if (shouldWaitForAuthoritativeStream()) {
        return SongUrlResult.WaitingForAuthoritativeStream
    }

    val result = resolve()
    return if (shouldWaitForAuthoritativeStream()) {
        SongUrlResult.WaitingForAuthoritativeStream
    } else {
        result
    }
}
