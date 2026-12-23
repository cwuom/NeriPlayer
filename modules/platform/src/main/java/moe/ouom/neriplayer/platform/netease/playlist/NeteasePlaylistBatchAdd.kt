package moe.ouom.neriplayer.platform.netease.playlist

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.platform.netease.playlist/NeteasePlaylistBatchAdd
 * Created: 2026/8/10
 */

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.common.logging.NPLogger

/** 登录失败无法通过拆分恢复，524 仍需隔离批次中的失败歌曲 */
private val NETEASE_WHOLE_BATCH_REJECTION_CODES = setOf(301, 401)

/** 限流或网络异常时整次同步最多退避重试的次数 */
internal const val NETEASE_PLAYLIST_ADD_MAX_TRANSIENT_RETRIES = 3
private const val NETEASE_PLAYLIST_ADD_BACKOFF_MS = 1_000L

/** 单次添加请求的结果 */
sealed interface NeteasePlaylistAddOutcome {
    data object Ok : NeteasePlaylistAddOutcome

    /**
     * 网易云明确拒绝了这批歌曲, [message] 是接口返回的原因。
     * [interruptedBy] 是单曲补救请求没有得到明确答复的原因, 不为 null 时稍后重试仍可能成功。
     */
    data class Rejected(
        val code: Int,
        val message: String?,
        val interruptedBy: Transient? = null
    ) : NeteasePlaylistAddOutcome {
        val reason: String
            get() = message ?: "code $code"
    }

    /** 网络异常、响应无法解析或被限流, 稍后重试可能成功 */
    data class Transient(val code: Int, val message: String?) : NeteasePlaylistAddOutcome {
        /** 没有拿到可用的响应，和服务端明确限流不同 */
        val isNetworkFailure: Boolean
            get() = code == -1
    }
}

data class NeteasePlaylistBatchAddResult(
    val addedIds: Set<Long>,
    val failedIds: Set<Long>,
    /** [failedIds] 中被网易云明确拒绝的歌曲及拒绝原因 */
    val rejections: Map<Long, NeteasePlaylistAddOutcome.Rejected> = emptyMap(),
    /** 重试耗尽后让剩余歌曲不再提交的原因，全部提交过时为 null */
    val stoppedBy: NeteasePlaylistAddOutcome.Transient? = null
) {
    /** [failedIds] 中因限流或网络问题没有得到明确答复的歌曲及原因, 稍后重试可能成功 */
    val interruptions: Map<Long, NeteasePlaylistAddOutcome.Transient>
        get() {
            val reasons = LinkedHashMap<Long, NeteasePlaylistAddOutcome.Transient>()
            for (id in failedIds) {
                val rejected = rejections[id]
                val reason = if (rejected == null) stoppedBy else rejected.interruptedBy
                if (reason != null) reasons[id] = reason
            }
            return reasons
        }
}

data class NeteasePlaylistFailedSongResolution(
    val unresolvedFailedIds: Set<Long>,
    val skippedUnsupported: Int
)

/**
 * [pause] 用于限流退避, 参数是需要等待的毫秒数。
 * [stopWhenSongThrottled] 为 true 时, 单曲补救请求持续被限流后不再提交剩余歌曲。
 * [maxRetries] 是没有得到明确答复的请求最多重发几次, 为 0 时不重发, 剩余歌曲也不再提交。
 */
suspend fun addNeteasePlaylistSongIdsInBatches(
    songIds: List<Long>,
    batchSize: Int,
    pause: (Long) -> Unit,
    stopWhenSongThrottled: Boolean = false,
    maxRetries: Int = NETEASE_PLAYLIST_ADD_MAX_TRANSIENT_RETRIES,
    addBatch: suspend (List<Long>) -> NeteasePlaylistAddOutcome
): NeteasePlaylistBatchAddResult {
    require(batchSize > 0) { "batchSize must be positive" }
    val batches = songIds.asSequence()
        .filter { it > 0L }
        .distinct()
        .chunked(batchSize)
        .toList()
    val adder = NeteasePlaylistBatchAdder(
        addBatch = addBatch,
        pause = pause,
        stopWhenSongThrottled = stopWhenSongThrottled,
        maxRetries = maxRetries
    )
    for (batch in batches) {
        adder.submit(batch)
    }
    return adder.result()
}

private class NeteasePlaylistBatchAdder(
    private val addBatch: suspend (List<Long>) -> NeteasePlaylistAddOutcome,
    private val pause: (Long) -> Unit,
    private val stopWhenSongThrottled: Boolean,
    private val maxRetries: Int
) {
    private val addedIds = LinkedHashSet<Long>()
    private val failedIds = LinkedHashSet<Long>()
    private val rejections = LinkedHashMap<Long, NeteasePlaylistAddOutcome.Rejected>()
    private var transientRetries = 0
    private var stoppedBy: NeteasePlaylistAddOutcome.Transient? = null

    suspend fun submit(ids: List<Long>) {
        currentCoroutineContext().ensureActive()
        if (stoppedBy != null) {
            failedIds.addAll(ids)
            return
        }
        val outcome = runCatching { addBatch(ids) }
            .getOrElse {
                if (it is CancellationException) throw it
                NeteasePlaylistAddOutcome.Transient(-1, it.message)
            }
        when (outcome) {
            is NeteasePlaylistAddOutcome.Rejected -> reject(ids, outcome)
            is NeteasePlaylistAddOutcome.Transient -> retryLater(ids, outcome)
            else -> addedIds.addAll(ids)
        }
    }

    fun result() = NeteasePlaylistBatchAddResult(addedIds, failedIds, rejections, stoppedBy)

    private suspend fun reject(ids: List<Long>, rejected: NeteasePlaylistAddOutcome.Rejected) {
        if (ids.size > 1 && rejected.code !in NETEASE_WHOLE_BATCH_REJECTION_CODES) {
            // 二分拆分本身有界，避免固定请求数跳过尚未尝试的歌曲
            val midpoint = ids.size / 2
            submit(ids.subList(0, midpoint))
            submit(ids.subList(midpoint, ids.size))
            return
        }
        NPLogger.w("LocalPlaylistRepo", "NetEase rejected songs $ids: code=${rejected.code}, message=${rejected.message}")
        failedIds.addAll(ids)
        ids.forEach { rejections[it] = rejected }
        if (stopWhenSongThrottled) stoppedBy = rejected.interruptedBy?.takeUnless { it.isNetworkFailure }
    }

    private suspend fun retryLater(ids: List<Long>, transient: NeteasePlaylistAddOutcome.Transient) {
        if (transientRetries >= maxRetries) {
            NPLogger.w("LocalPlaylistRepo", "addSongsToPlaylist still failing after $transientRetries retries, stop syncing: $transient")
            stoppedBy = transient
            failedIds.addAll(ids)
            return
        }
        NPLogger.w("LocalPlaylistRepo", "addSongsToPlaylist transient failure, retry ${transientRetries + 1}/$maxRetries: size=${ids.size}, outcome=$transient")
        pause(NETEASE_PLAYLIST_ADD_BACKOFF_MS shl transientRetries)
        transientRetries += 1
        submit(ids)
    }
}

fun classifyNeteasePlaylistAddFailures(
    failedIds: Collection<Long>,
    batchSize: Int,
    resolveBatch: (List<Long>) -> Set<Long>?
): NeteasePlaylistFailedSongResolution {
    require(batchSize > 0) { "batchSize must be positive" }
    val distinctIds = failedIds.asSequence()
        .filter { it > 0L }
        .distinct()
        .toList()
    if (distinctIds.isEmpty()) {
        return NeteasePlaylistFailedSongResolution(
            unresolvedFailedIds = emptySet(),
            skippedUnsupported = 0
        )
    }

    val unresolvedFailedIds = LinkedHashSet<Long>(distinctIds.size)
    var skippedUnsupported = 0
    distinctIds.chunked(batchSize).forEach { ids ->
        val resolvedIds = resolveBatch(ids)
        if (resolvedIds == null) {
            unresolvedFailedIds.addAll(ids)
            return@forEach
        }
        ids.forEach { id ->
            if (id in resolvedIds) {
                unresolvedFailedIds.add(id)
            } else {
                skippedUnsupported += 1
            }
        }
    }
    return NeteasePlaylistFailedSongResolution(
        unresolvedFailedIds = unresolvedFailedIds,
        skippedUnsupported = skippedUnsupported
    )
}
