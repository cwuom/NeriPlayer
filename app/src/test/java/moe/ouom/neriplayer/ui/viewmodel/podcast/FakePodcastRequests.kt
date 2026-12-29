package moe.ouom.neriplayer.ui.viewmodel.podcast

import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.platform.netease.podcast.NeteasePodcastRequests
import org.json.JSONArray
import org.json.JSONObject

/** 假的网易云播客接口。[calls] 记下发过哪些请求，[answer] 给出每个请求的响应 */
internal class FakePodcastRequests(override var account: String? = null) : NeteasePodcastRequests {
    val calls = ArrayList<String>()
    var answer: suspend (call: String) -> String = { radios(1L) }

    private suspend fun reply(call: String): String {
        calls += call
        return answer(call)
    }

    // 接口里这些不是 suspend，测试里也不需要让它们等
    private fun replyNow(call: String): String = kotlinx.coroutines.runBlocking { reply(call) }

    override fun categories() = replyNow("categories")
    override fun recommended() = replyNow("recommended")
    override fun hot(categoryId: Long?, limit: Int, offset: Int) = replyNow("hot:${categoryId ?: "all"}:$offset")
    override fun recommendedIn(categoryId: Long, limit: Int) = replyNow("recommended:$categoryId")
    override fun hostRadios(userId: Long) = replyNow("host:$userId")
    override suspend fun songDetail(songId: Long) = reply("song:$songId")
    override fun radio(radioId: Long) = replyNow("radio:$radioId")
    override fun programs(radioId: Long, limit: Int, offset: Int, oldestFirst: Boolean) =
        replyNow("programs:$radioId:$offset:${if (oldestFirst) "oldest" else "newest"}")
    override suspend fun searchRadios(keyword: String, limit: Int) = reply("search radios:$keyword")
    override fun searchPrograms(keyword: String, limit: Int, offset: Int) =
        replyNow("search episodes:$keyword${if (offset > 0) ":$offset" else ""}")
    override suspend fun subscriptions(limit: Int, offset: Int) = reply("subscriptions")
    override fun setSubscribed(radioId: Long, subscribed: Boolean) = replyNow("${if (subscribed) "subscribe" else "unsubscribe"}:$radioId")

    companion object {
        const val OK = """{"code":200}"""
        const val REJECTED = """{"code":405}"""

        fun radios(vararg ids: Long, more: Boolean = false, episodes: Int = 10): String = radios(ids.map { radio(it, episodes) }, more)

        fun radios(radios: List<NeteasePodcastRadio>, more: Boolean = false): String =
            JSONObject().put("code", 200).put("hasMore", more).put("djRadios", JSONArray(radios.map(::json))).toString()

        fun radio(id: Long, episodes: Int = 10) = NeteasePodcastRadio(id, "Podcast $id", creatorName = "Host $id", programCount = episodes)

        fun categories(vararg ids: Long): String = JSONObject().put("code", 200)
            .put("categories", JSONArray(ids.map { JSONObject().put("id", it).put("name", "Category $it") })).toString()

        fun detail(radio: NeteasePodcastRadio): String = JSONObject().put("code", 200).put("djRadio", json(radio)).toString()

        fun found(vararg ids: Long): String =
            JSONObject().put("code", 200).put("result", JSONObject().put("djRadios", JSONArray(ids.map { json(radio(it)) }))).toString()

        /** 音频编号是单集编号加 1000 */
        fun episodes(vararg ids: Long, more: Boolean = false): String =
            JSONObject().put("code", 200).put("more", more).put("programs", JSONArray(ids.map(::episode))).toString()

        fun foundEpisodes(vararg ids: Long, more: Boolean = false): String = JSONObject().put("code", 200).put(
            "data", JSONObject().put("hasMore", more).put("resources", JSONArray(ids.map { JSONObject().put("baseInfo", episode(it)) }))
        ).toString()

        private fun episode(id: Long) = JSONObject().put("id", id).put("name", "Episode $id").put("createTime", 1_766_620_800_000L)
            .put("listenerCount", 1200).put("duration", 300_000L)
            .put("mainSong", JSONObject().put("id", id + 1000)).put("radio", JSONObject().put("name", "Podcast 1"))

        private fun json(radio: NeteasePodcastRadio) = JSONObject().put("id", radio.id).put("name", radio.name)
            .put("dj", JSONObject().put("nickname", radio.creatorName)).put("desc", radio.description).put("category", radio.category)
            .put("programCount", radio.programCount).put("subCount", radio.subCount).put("subed", radio.subscribed)
    }
}
