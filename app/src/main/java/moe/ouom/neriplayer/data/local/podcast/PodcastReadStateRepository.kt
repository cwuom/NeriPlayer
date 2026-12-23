package moe.ouom.neriplayer.data.local.podcast

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.security.MessageDigest

/** 某个订阅电台上次浏览到的节目总数。 */
data class PodcastReadState(
    val programCount: Int = 0,
    val newestProgramId: Long = 0L
)

/**
 * 播客更新提醒只保存在本机：首次看到的订阅作为已读基线，之后按电台节目总数差计算新单集。
 * 不依赖网易云是否提供未读接口，也不会把历史节目误报成更新。
 */
class PodcastReadStateRepository private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _states = MutableStateFlow<Map<Long, PodcastReadState>>(emptyMap())
    val states: StateFlow<Map<Long, PodcastReadState>> = _states.asStateFlow()
    private var accountKey: String = ""

    @Synchronized
    fun selectAccount(cookie: String?) {
        val nextKey = cookie?.takeIf { it.isNotBlank() }?.let(::sha256) ?: "anonymous"
        if (nextKey == accountKey) return
        accountKey = nextKey
        _states.value = readStates()
    }

    /** 建立首次订阅基线，并返回当前各电台未读数。 */
    @Synchronized
    fun refresh(radios: List<moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio>): Map<Long, Int> {
        if (accountKey.isBlank()) return emptyMap()
        val next = _states.value.toMutableMap()
        val subscribedIds = radios.mapTo(mutableSetOf()) { it.id }
        next.keys.retainAll(subscribedIds)
        radios.forEach { radio ->
            if (radio.id !in next) {
                next[radio.id] = PodcastReadState(programCount = radio.programCount.coerceAtLeast(0))
            }
        }
        persist(next)
        return unreadCounts(radios, next)
    }

    @Synchronized
    fun markRead(
        radio: moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio,
        newestProgramId: Long = 0L,
        programCount: Int = radio.programCount
    ) {
        val next = _states.value.toMutableMap()
        val previous = next[radio.id]
        next[radio.id] = PodcastReadState(
            programCount = maxOf(previous?.programCount ?: 0, programCount.coerceAtMost(radio.programCount.coerceAtLeast(0))),
            newestProgramId = newestProgramId.takeIf { it > 0L } ?: previous?.newestProgramId ?: 0L
        )
        persist(next)
    }

    @Synchronized
    fun markAllRead(radios: List<moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio>) {
        val next = _states.value.toMutableMap()
        radios.forEach { radio ->
            next[radio.id] = PodcastReadState(
                programCount = maxOf(next[radio.id]?.programCount ?: 0, radio.programCount.coerceAtLeast(0)),
                newestProgramId = next[radio.id]?.newestProgramId ?: 0L
            )
        }
        persist(next)
    }

    @Synchronized
    fun remove(radioId: Long) {
        persist(_states.value - radioId)
    }

    private fun persist(states: Map<Long, PodcastReadState>) {
        _states.value = states.toMap()
        if (accountKey.isBlank()) return
        val json = JSONObject()
        states.forEach { (id, state) ->
            json.put(id.toString(), JSONObject()
                .put("count", state.programCount)
                .put("newest", state.newestProgramId))
        }
        prefs.edit().putString(accountKey, json.toString()).apply()
    }

    private fun readStates(): Map<Long, PodcastReadState> {
        if (accountKey.isBlank()) return emptyMap()
        val raw = prefs.getString(accountKey, null) ?: return emptyMap()
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        return buildMap {
            root.keys().forEach { key ->
                val id = key.toLongOrNull() ?: return@forEach
                val item = root.optJSONObject(key) ?: return@forEach
                put(id, PodcastReadState(
                    programCount = item.optInt("count", 0).coerceAtLeast(0),
                    newestProgramId = item.optLong("newest", 0L).coerceAtLeast(0L)
                ))
            }
        }
    }

    private fun unreadCounts(
        radios: List<moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio>,
        states: Map<Long, PodcastReadState>
    ): Map<Long, Int> = buildMap {
        radios.forEach { radio ->
            val previous = states[radio.id] ?: return@forEach
            val count = (radio.programCount - previous.programCount).coerceAtLeast(0)
            if (count > 0) put(radio.id, count)
        }
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }

    companion object {
        private const val PREFS_NAME = "netease_podcast_read_states"
        @Volatile private var instance: PodcastReadStateRepository? = null

        fun getInstance(context: Context): PodcastReadStateRepository =
            instance ?: synchronized(this) {
                instance ?: PodcastReadStateRepository(context).also { instance = it }
            }
    }
}
