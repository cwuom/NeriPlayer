package moe.ouom.neriplayer.platform.youtube.api.playback

import moe.ouom.neriplayer.common.logging.NPLogger

/**
 * googlevideo 拒绝直链 (403) 的记录
 *
 * 播放和下载各用一个 repository 实例, 一边撞上的结论另一边也该看到, 所以放在进程级.
 * 某首歌某个 client 的流被拒后, 这首歌先问别的 client; 带 pot 的流连续被拒,
 * 说明这个会话铸出的 token 普遍不被认, 一段时间内整体先问不需要 token 的 client,
 * 省得每首歌都白付一次铸造、校验和回退. WEB_REMIX、WEB_CREATOR、TV 挂的是同一个会话 token,
 * 哪个 client 被拒都算数. 铸不出 token、或不带 token 的流被拦下时同样先问不需要 token 的 client,
 * 这种情况一次就够: 每首歌都要白等几秒, VISIONOS 却一次就成
 */
internal object YouTubeStreamRejections {
    private const val TAG = "YouTubeMusicPlayback"
    private const val GVS_REJECTION_THRESHOLD = 2
    private const val GVS_COOLDOWN_MS = 30L * 60L * 1000L
    private const val TOKENLESS_FIRST_MS = 30L * 60L * 1000L
    private const val VIDEO_REJECTION_TTL_MS = 30L * 60L * 1000L
    private const val MAX_TRACKED_VIDEOS = 128
    private const val MAX_TRACKED_STREAMS = 128

    private val lock = Any()
    private var gvsRejections = 0
    private var gvsCoolingDownUntilMs = 0L
    private var tokenlessFirstUntilMs = 0L
    private val rejectedClientsByVideo = LinkedHashMap<String, MutableMap<String, Long>>()
    // 同一条链接会从两个 repository、多次恢复里重复报上来, 只能算一次拒绝
    private val recordedStreams = LinkedHashSet<String>()
    // reset() 时加一; 探测是同步请求, 换会话前发出的探测可能在 reset() 之后才回来
    private var generation = 0L

    /** 发起探测前取一次, 写入时据此丢掉换会话之前的结论 */
    fun currentGeneration(): Long = synchronized(lock) { generation }

    /**
     * @param expectedGeneration 探测发起时的 [currentGeneration]; 为 null 时不比对
     * @return 这条链接之前没记过且没有过时时为 true
     */
    fun record(
        videoId: String,
        clientName: String,
        hadPoToken: Boolean,
        streamUrl: String,
        nowMs: Long = System.currentTimeMillis(),
        expectedGeneration: Long? = null
    ): Boolean {
        synchronized(lock) {
            if (isStaleLocked(expectedGeneration)) return false
            if (!recordedStreams.add(streamUrl)) return false
            trimOldest(recordedStreams, MAX_TRACKED_STREAMS)
            if (clientName.isNotBlank()) {
                val clients = rejectedClientsByVideo.remove(videoId) ?: mutableMapOf()
                clients[clientName] = nowMs + VIDEO_REJECTION_TTL_MS
                rejectedClientsByVideo[videoId] = clients
                trimOldest(rejectedClientsByVideo.keys, MAX_TRACKED_VIDEOS)
            }
            // 探测可能在冷却到期后才回 403, 先把到期的计数清掉, 否则这一次会直接续上半小时
            isGvsCoolingDownLocked(nowMs)
            if (hadPoToken && clientName in DIRECT_CLIENTS_REQUIRING_PO_TOKEN &&
                ++gvsRejections >= GVS_REJECTION_THRESHOLD
            ) {
                gvsCoolingDownUntilMs = nowMs + GVS_COOLDOWN_MS
                NPLogger.w(TAG, "GVS PO tokens keep being rejected, prefer tokenless clients: rejections=$gvsRejections, cooldownMs=$GVS_COOLDOWN_MS")
            }
            if (!hadPoToken && clientName in DIRECT_CLIENTS_REQUIRING_PO_TOKEN) {
                NPLogger.w(TAG, "stream without PO token rejected, prefer tokenless clients: client=$clientName, durationMs=$TOKENLESS_FIRST_MS")
                tokenlessFirstUntilMs = nowMs + TOKENLESS_FIRST_MS
            }
            return true
        }
    }

    /**
     * 会话等了也没铸出 GVS token
     *
     * 这时要 token 的 client 解析一首就要白耗几秒 (等 token、尾字节探测) 才轮到 VISIONOS,
     * 半小时内先问不需要 token 的 client; 要 token 的仍留在后面兜底登录才能放的内容
     */
    fun recordGvsTokenUnavailable(nowMs: Long = System.currentTimeMillis(), expectedGeneration: Long? = null) {
        synchronized(lock) {
            if (isStaleLocked(expectedGeneration)) return
            NPLogger.w(TAG, "GVS PO token cannot be minted, prefer tokenless clients: durationMs=$TOKENLESS_FIRST_MS")
            tokenlessFirstUntilMs = nowMs + TOKENLESS_FIRST_MS
        }
    }

    /** token 通过了校验, 连续被拒的计数从头算 */
    fun recordGvsAccepted(nowMs: Long = System.currentTimeMillis(), expectedGeneration: Long? = null) {
        synchronized(lock) {
            if (isStaleLocked(expectedGeneration)) return
            if (!isGvsCoolingDownLocked(nowMs)) gvsRejections = 0
        }
    }

    /** 这首歌解析时该往后放的 client */
    fun deprioritizedClients(videoId: String, nowMs: Long = System.currentTimeMillis()): Set<String> =
        synchronized(lock) {
            val clients = rejectedClientsByVideo[videoId]
            clients?.entries?.removeAll { it.value <= nowMs }
            if (clients != null && clients.isEmpty()) rejectedClientsByVideo.remove(videoId)
            val rejected = clients?.keys?.toSet().orEmpty()
            if (isGvsCoolingDownLocked(nowMs) || nowMs < tokenlessFirstUntilMs) {
                rejected + DIRECT_CLIENTS_REQUIRING_PO_TOKEN
            } else {
                rejected
            }
        }

    fun isGvsCoolingDown(nowMs: Long = System.currentTimeMillis()): Boolean =
        synchronized(lock) { isGvsCoolingDownLocked(nowMs) }

    fun reset() {
        synchronized(lock) {
            generation++
            gvsRejections = 0
            gvsCoolingDownUntilMs = 0L
            tokenlessFirstUntilMs = 0L
            rejectedClientsByVideo.clear()
            recordedStreams.clear()
        }
    }

    private fun isStaleLocked(expectedGeneration: Long?): Boolean =
        expectedGeneration != null && expectedGeneration != generation

    private fun isGvsCoolingDownLocked(nowMs: Long): Boolean {
        if (gvsCoolingDownUntilMs == 0L) return false
        if (nowMs < gvsCoolingDownUntilMs) return true
        // 冷却结束重新计数, 否则之后单独一次拒绝就会立刻再冷却半小时
        gvsCoolingDownUntilMs = 0L
        gvsRejections = 0
        return false
    }

    private fun trimOldest(keys: MutableSet<String>, maxSize: Int) {
        while (keys.size > maxSize) {
            val oldest = keys.firstOrNull() ?: break
            keys.remove(oldest)
        }
    }
}

/**
 * 被拒过的 client 挪到最后, 不需要 GVS token 的 client 提到最前
 *
 * 被拒的 client 仍留在末尾兜底: 只有它能放的内容 (会员专享等) 不能因此彻底放不了
 */
internal fun <T> reorderPlayerClientsAfterStreamRejection(
    profiles: List<T>,
    clientName: (T) -> String,
    deprioritized: Set<String>
): List<T> {
    if (deprioritized.isEmpty()) return profiles
    val (rejected, rest) = profiles.partition { clientName(it) in deprioritized }
    val (tokenless, others) = rest.partition { clientName(it) in DIRECT_CLIENTS_WITHOUT_PO_TOKEN }
    return tokenless + others + rejected
}
