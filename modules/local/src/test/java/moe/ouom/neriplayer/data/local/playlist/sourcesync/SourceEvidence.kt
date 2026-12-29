package moe.ouom.neriplayer.data.local.playlist.sourcesync

import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import org.json.JSONArray
import org.json.JSONObject

/**
 * 一个来源这一轮的原始回答说明了什么
 *
 * 只看平台给的 JSON，不用被测代码里的任何判断，两边才不会错在同一个地方。
 * 写明是别的收藏夹、歌单或合集的回答，不算这个来源说的
 */
internal class SourceEvidence(
    private val remoteId: Long,
    private val readings: List<Reading>,
    private val result: PlaylistSourceFetchResult
) {
    private val reads = readings.first()
    private val check = readings.drop(1).singleOrNull { it.answers.isNotEmpty() }

    /** 说到过的歌，不管那份回答自己通不通 */
    val mentioned: Set<String> = readings.flatMap { it.answers }.flatMapTo(HashSet()) { answer ->
        when (answer.kind) {
            AnswerKind.FOLDER_PAGE, AnswerKind.FOLDER_IDS -> answer.entries().filter { it.first == VIDEO }.map { biliKey(it.second) }
            AnswerKind.SEASON_PAGE -> answer.archives().map { biliKey(it.id("aid")) }.filterNot { it == biliKey(0L) }
            AnswerKind.PLAYLIST -> (answer.listed() + answer.shown()).filter { it > 0L }.map(::neteaseKey)
            AnswerKind.SONGS -> emptyList()
        }
    }

    /** 为什么证明不了没说到的歌已经不在；读的那一遍和核对的那一遍各自都说得通时是空的 */
    val doubt: String? = if (check == null) "never checked" else reads.flaw() ?: check.flaw()

    /** 读的时候原样给出来、能播放的歌，都该加得进歌单；平台说没变化时用的是以前的记录 */
    val playable: Set<String> = if (result is PlaylistSourceFetchResult.Unchanged) emptySet() else reads.playable()

    /** 每一遍问了什么、答得怎么样，出错时用来看经过 */
    val trail: String = readings.filter { it.answers.isNotEmpty() }.joinToString(" / ") { reading ->
        reading.answers.joinToString { "${it.kind} ${it.page} ${it.outcome()}" }
    }

    private fun LoggedAnswer.outcome(): String = when {
        said == null -> "failed: ${reply.httpCode} ${reply.body.take(12)}"
        kind == AnswerKind.FOLDER_PAGE -> "${medias().size} of ${data()?.optJSONObject("info")?.opt("media_count")}"
        else -> "ok"
    }

    private fun Reading.playable(): Set<String> = answers.flatMapTo(HashSet()) { answer ->
        when (answer.kind) {
            AnswerKind.FOLDER_PAGE -> answer.medias().filter { it.isIntact("id") { id -> BiliEntry(id).json() } }.map { biliKey(it.id("id")) }
            AnswerKind.SEASON_PAGE -> answer.archives().filter { it.isIntact("aid", ::archiveJson) }.map { biliKey(it.id("aid")) }
            AnswerKind.PLAYLIST -> {
                val details = answers.flatMap { if (it.kind == AnswerKind.SONGS) it.songs("songs") else it.playlist()?.objects("tracks").orEmpty() }
                val received = details.filter { it.isIntact("id", ::songJson) }.map { it.id("id") }
                (answer.listed().ifEmpty { answer.shown() } intersect received.toSet()).map(::neteaseKey)
            }
            else -> emptyList()
        }
    }

    private fun Reading.flaw(): String? {
        val playlist = answers.firstOrNull { it.kind == AnswerKind.PLAYLIST }
        return if (playlist != null) playlist.playlistFlaw() else folderFlaw()
    }

    private fun LoggedAnswer.playlistFlaw(): String? {
        val playlist = playlist() ?: return "no playlist"
        val listed = listed()
        val shown = shown()
        return when {
            playlist.optLong("id") != remoteId -> "playlist without its id"
            playlist.optJSONArray("trackIds") == null -> "no trackIds"
            listed.hasGaps() || shown.hasGaps() -> "songs repeated or unreadable"
            playlist.opt("trackCount") != listed.size -> "trackCount ${playlist.opt("trackCount")} for ${listed.size} songs"
            !listed.containsAll(shown) -> "tracks not in trackIds"
            else -> null
        }
    }

    private fun Reading.folderFlaw(): String? {
        val pages = answers.filter { it.kind == AnswerKind.FOLDER_PAGE }.sortedBy { it.page }
        val ids = answers.firstOrNull { it.kind == AnswerKind.FOLDER_IDS }
        val entries = pages.flatMap { it.entries() }
        val named = ids?.entries().orEmpty()
        val total = pages.firstOrNull()?.data()?.optJSONObject("info")?.opt("media_count") ?: named.size
        return pages.pagesFlaw() ?: when {
            pages.isEmpty() && ids == null -> "nothing answered"
            entries.any { it.second <= 0L || it.first <= 0L } || entries.hasRepeats() -> "videos repeated or unreadable"
            pages.isNotEmpty() && entries.size == total -> null
            ids?.said?.optJSONArray("data") == null -> "${entries.size} videos of $total and no id list"
            named.any { it.second <= 0L || it.first <= 0L } || named.hasRepeats() -> "ids repeated or unreadable"
            named.size != total || (entries + named).distinct().size != total -> "${entries.size} videos and ${named.size} ids of $total"
            else -> null
        } ?: (entries + named).filter { it.first == COLLECTION }.distinct().firstNotNullOfOrNull { seasonFlaw(it.second) }
    }

    private fun List<LoggedAnswer>.pagesFlaw(): String? {
        val infos = map { it.data()?.optJSONObject("info") ?: return "page ${it.page} failed" }
        // 没说就当后面还有
        val more = map { it.data()?.opt("has_more") as? Boolean ?: true }
        return when {
            isEmpty() -> null
            map { it.page } != List(size) { it + 1 } -> "pages missing"
            infos.any { it.optLong("id") != remoteId } -> "page without the folder's id"
            infos.map { it.opt("media_count") }.distinct().size != 1 -> "totals ${infos.map { it.opt("media_count") }}"
            more != List(size) { it < size - 1 } -> "has_more $more"
            else -> null
        }
    }

    private fun Reading.seasonFlaw(season: Long): String? {
        val pages = answers.filter { it.kind == AnswerKind.SEASON_PAGE && it.owner == season }.sortedBy { it.page }
        val videos = pages.flatMap { it.archives() }.map { it.id("aid") }
        val totals = pages.flatMap { listOf(it.data()?.optJSONObject("meta")?.opt("total"), it.data()?.optJSONObject("page")?.opt("total")) }
        return when {
            pages.isEmpty() || pages.any { it.said == null } -> "collection $season not read"
            pages.any { it.data()?.optJSONObject("meta")?.optLong("season_id") != season } -> "collection page without its id"
            videos.hasGaps() -> "collection videos repeated or unreadable"
            totals.any { it != videos.size } -> "${videos.size} collection videos, totals $totals"
            else -> null
        }
    }

    private fun LoggedAnswer.data(): JSONObject? = said?.optJSONObject("data")

    private fun LoggedAnswer.playlist(): JSONObject? = said?.optJSONObject("playlist")?.takeIf { it.speaksFor("id", remoteId) }

    private fun LoggedAnswer.listed(): List<Long> = playlist()?.objects("trackIds").orEmpty().map { it.id("id") }

    private fun LoggedAnswer.shown(): List<Long> = playlist()?.objects("tracks").orEmpty().map { it.id("id") }

    private fun LoggedAnswer.songs(name: String): List<JSONObject> = said?.objects(name).orEmpty()

    /** 每一条的类型和编号，读不懂的是 0 */
    private fun LoggedAnswer.entries(): List<Pair<Long, Long>> {
        val listed = if (kind == AnswerKind.FOLDER_IDS) said?.objects("data").orEmpty() else medias()
        return listed.map { it.id("type") to it.id("id") }
    }

    private fun LoggedAnswer.medias(): List<JSONObject> =
        data()?.takeIf { it.optJSONObject("info").speaksFor("id", remoteId) }?.objects("medias").orEmpty()

    private fun LoggedAnswer.archives(): List<JSONObject> =
        data()?.takeIf { it.optJSONObject("meta").speaksFor("season_id", owner) }?.objects("archives").orEmpty()

    private companion object {
        const val VIDEO = 2L
        const val COLLECTION = 21L

        fun JSONObject?.speaksFor(field: String, id: Long): Boolean = this == null || optLong(field).let { it == id || it <= 0L }

        /** 读不懂的条目留一个空的占位，数目才对得上 */
        fun JSONObject.objects(name: String): List<JSONObject> =
            optJSONArray(name)?.let { list -> List(list.length()) { list.optJSONObject(it) ?: JSONObject() } }.orEmpty()

        fun JSONObject.id(name: String): Long = optLong(name).coerceAtLeast(0L)

        fun JSONObject.isIntact(id: String, healthy: (Long) -> JSONObject): Boolean =
            this.id(id) > 0L && toString() == JSONObject(healthy(this.id(id)).toString()).toString()

        fun List<Long>.hasGaps(): Boolean = any { it <= 0L } || hasRepeats()

        fun List<Any>.hasRepeats(): Boolean = distinct().size != size
    }
}
