package moe.ouom.neriplayer.data.local.playlist.sourcesync

import moe.ouom.neriplayer.data.local.playlist.sourcesync.Reply.Ends
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSource
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.data.model.playlist.sync.playlistSyncSourceKey
import org.json.JSONObject

internal enum class AnswerKind(val platform: PlaylistSyncSourceType) {
    FOLDER_PAGE(PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER),
    FOLDER_IDS(PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER),
    SEASON_PAGE(PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER),
    PLAYLIST(PlaylistSyncSourceType.NETEASE_PLAYLIST),
    SONGS(PlaylistSyncSourceType.NETEASE_PLAYLIST);

    /** 合集和歌曲详情的请求里没写是替哪个来源问的 */
    val namesSource: Boolean get() = this != SEASON_PAGE && this != SONGS
}

internal class LoggedAnswer(val kind: AnswerKind, val owner: Long, val page: Int, val reply: Reply) {
    /** 平台说成功了才算回答，别的都没说来源里有什么 */
    val said: JSONObject? by lazy {
        val success = if (kind.platform == PlaylistSyncSourceType.NETEASE_PLAYLIST) 200 else 0
        reply.takeIf { it.httpCode == 200 }?.let { runCatching { JSONObject(it.body) }.getOrNull() }
            ?.takeIf { it.opt("code") == success }
    }
}

/** 把一个来源读一遍，[phase] 是这一轮里的第几遍 */
internal class Reading(val sourceKey: String, val phase: Int) {
    val answers = ArrayList<LoggedAnswer>()
}

/** 发出去的一个请求；[answeredAt] 是空的就还没等到回答 */
internal class Asked(val reading: Reading, val kind: AnswerKind, val owner: Long, val askedAt: Int) {
    val sourceKey: String get() = reading.sourceKey
    val phase: Int get() = reading.phase
    var answeredAt: Int? = null
    var ends: Ends = Ends.NOTHING
}

/** 记下平台这一轮实际给出的每个回答，对不对都照原样留着 */
internal class AnswerLog {
    private val readings = HashMap<String, MutableList<Reading>>()
    private val results = HashMap<String, PlaylistSourceFetchResult>()
    private val sourceAsked = HashMap<PlaylistSyncSourceType, String>()
    private val requests = ArrayList<Asked>()
    private var events = 0

    @Synchronized
    fun startRound() {
        readings.clear()
        results.clear()
        requests.clear()
    }

    /** 从这里起重新读这个来源，之前读到的不再算数 */
    @Synchronized
    fun startReading(sourceKey: String) {
        val phase = readings[sourceKey]?.last()?.phase?.plus(1) ?: 0
        readings[sourceKey] = mutableListOf(Reading(sourceKey, phase))
    }

    /** 读完以后再问这个来源，就是在核对 */
    @Synchronized
    fun finishReading(sourceKey: String, result: PlaylistSourceFetchResult) {
        results[sourceKey] = result
        startCheck(readings.getValue(sourceKey))
    }

    @Synchronized
    fun asking(kind: AnswerKind, owner: Long, page: Int): Asked {
        if (kind.namesSource) sourceAsked[kind.platform] = playlistSyncSourceKey(kind.platform, owner)
        val ofSource = readings.getValue(sourceAsked.getValue(kind.platform))
        val again = kind.namesSource && ofSource.last().answers.any { it.kind == kind && it.page == page }
        return Asked(if (again) startCheck(ofSource) else ofSource.last(), kind, owner, ++events).also { requests += it }
    }

    @Synchronized
    fun answered(asked: Asked, answer: LoggedAnswer) {
        asked.reading.answers += answer
        asked.answeredAt = ++events
        asked.ends = answer.reply.ends
    }

    /** 这一轮没读过就是空的 */
    @Synchronized
    fun evidenceOf(source: PlaylistSyncSource): SourceEvidence? {
        val result = results[source.sourceKey] ?: return null
        return SourceEvidence(source.remoteId, readings.getValue(source.sourceKey).toList(), result)
    }

    /** 被明确拒绝之后又发的请求；同时发出的那一组最多三个，另外两个可能刚好在路上 */
    @Synchronized
    fun askedAfterRefusal(): List<String> = requests.filter { it.ends != Ends.NOTHING }.flatMap { refused ->
        val later = requests.filter { it.askedAt > checkNotNull(refused.answeredAt) && refused.ends(it) }
        val sameGroup = later.filter { it.reading === refused.reading && it.kind == refused.kind && it.owner == refused.owner }
        (later - sameGroup.take(2).toSet()).map { "${it.sourceKey} ${it.kind} after ${refused.sourceKey} ${refused.kind} was refused" }
    }

    private fun Asked.ends(other: Asked): Boolean = when (ends) {
        Ends.NOTHING -> false
        Ends.SOURCE -> other.sourceKey == sourceKey
        Ends.PLATFORM -> other.kind.platform == kind.platform
    }

    private fun startCheck(ofSource: MutableList<Reading>): Reading =
        Reading(ofSource.last().sourceKey, ofSource.last().phase + 1).also { ofSource += it }
}
