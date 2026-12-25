package moe.ouom.neriplayer.data.local.podcast

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import org.json.JSONException
import org.json.JSONObject

private const val PREFS_NAME = "netease_podcast_read_state"
private const val KEY_SEEN = "seen_program_counts"

/**
 * 记住每档订阅的播客上次看的时候有多少期，之后多出来的就是没看过的更新。
 *
 * 网易云没有提供未读数，所以只记在本机。第一次见到的播客按当时的期数算起，不会把以前的节目都当成更新
 */
class PodcastReadStateRepository(private val prefs: SharedPreferences) {
    private val seenCounts = MutableStateFlow(read())

    /** 播客编号对应已经看过的期数 */
    val seen: StateFlow<Map<Long, Int>> = seenCounts.asStateFlow()

    /**
     * 订阅列表取到以后对一遍：新订阅的从现在算起，节目被删减过的跟着降下来。
     * 列表里没有的也留着，它们可能是另一个账号订阅的，换回去时更新提示还在
     */
    @Synchronized
    fun sync(subscriptions: List<NeteasePodcastRadio>) = save(
        seenCounts.value + subscriptions.associate { radio -> radio.id to minOf(seenCounts.value[radio.id] ?: radio.programCount, radio.programCount) }
    )

    @Synchronized
    fun markRead(radios: List<NeteasePodcastRadio>) = save(
        seenCounts.value + radios.associate { it.id to maxOf(it.programCount, seenCounts.value[it.id] ?: 0) }
    )

    /** 取消订阅时调用，以后再订阅就重新从那时算起 */
    @Synchronized
    fun forget(radioId: Long) = save(seenCounts.value - radioId)

    private fun save(next: Map<Long, Int>) {
        if (next == seenCounts.value) return
        seenCounts.value = next
        prefs.edit { putString(KEY_SEEN, JSONObject(next.mapKeys { (id, _) -> id.toString() }).toString()) }
    }

    private fun read(): Map<Long, Int> {
        val saved = try {
            JSONObject(prefs.getString(KEY_SEEN, null) ?: return emptyMap())
        } catch (_: JSONException) {
            return emptyMap()
        }
        return saved.keys().asSequence().mapNotNull { key -> key.toLongOrNull()?.let { it to saved.optInt(key, 0) } }.toMap()
    }

    companion object {
        @Volatile
        private var instance: PodcastReadStateRepository? = null

        fun getInstance(context: Context): PodcastReadStateRepository = instance ?: synchronized(this) {
            instance ?: PodcastReadStateRepository(
                context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ).also { instance = it }
        }
    }
}

/** 每档播客有几期没看过，没有更新的不在里面 */
fun podcastUnreadCounts(subscriptions: List<NeteasePodcastRadio>, seen: Map<Long, Int>): Map<Long, Int> =
    subscriptions.associate { it.id to it.programCount - (seen[it.id] ?: it.programCount) }.filterValues { it > 0 }
