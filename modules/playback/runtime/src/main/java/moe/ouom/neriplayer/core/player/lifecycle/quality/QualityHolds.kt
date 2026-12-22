package moe.ouom.neriplayer.core.player.lifecycle.quality

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import moe.ouom.neriplayer.core.player.url.listenTogetherQualityRank
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.settings.SettingsRepository

/** 音质保持不变多久之后，这个平台其他音质的缓存才算过期 */
internal val OTHER_QUALITY_EXPIRY_MS = TimeUnit.DAYS.toMillis(14)

private const val PREFS_NAME = "neri_quality_cache_holds"
private const val FIELD_SEPARATOR = '|'
private const val QUALITY_SEPARATOR = ','

/** 某个平台从 [sinceMs] 起一直只用 [qualities]；默认音质和流量音质分开设置时两档都算在用 */
internal data class QualityHold(val qualities: Set<String>, val sinceMs: Long) {
    fun isExpired(nowMs: Long): Boolean = nowMs - sinceMs >= OTHER_QUALITY_EXPIRY_MS
}

/** 音质变了就从现在重新计时；记录的时间在未来说明系统时钟往回调过，也重新计时 */
internal fun QualityHold?.advance(qualities: Set<String>, nowMs: Long): QualityHold =
    if (this == null || this.qualities != qualities || sinceMs > nowMs) QualityHold(qualities, nowMs) else this

/** 各平台正在用的音质；默认音质认不出来的平台不列出，也就不会清它的缓存 */
internal fun chosenQualities(
    defaults: Map<PlaybackAudioSource, String>,
    mobile: Map<PlaybackAudioSource, String>,
    mobileFollowsDefault: Boolean
): Map<PlaybackAudioSource, Set<String>> = buildMap {
    defaults.forEach { (source, value) ->
        val default = knownQuality(source, value) ?: return@forEach
        val other = if (mobileFollowsDefault) null else mobile[source]?.let { knownQuality(source, it) }
        put(source, setOfNotNull(default, other))
    }
}

private fun knownQuality(source: PlaybackAudioSource, value: String): String? =
    value.trim().lowercase().takeIf { listenTogetherQualityRank(source, it) != null }

internal fun SettingsRepository.chosenQualitiesFlow(): Flow<Map<PlaybackAudioSource, Set<String>>> {
    val defaults = combine(audioQualityFlow, youtubeAudioQualityFlow, biliAudioQualityFlow) { netease, youtube, bili ->
        qualityBySource(netease, youtube, bili)
    }
    val mobile = combine(
        mobileDataNeteaseAudioQualityFlow, mobileDataYouTubeAudioQualityFlow, mobileDataBiliAudioQualityFlow
    ) { netease, youtube, bili -> qualityBySource(netease, youtube, bili) }
    return combine(defaults, mobile, mobileDataFollowDefaultAudioQualityFlow) { default, onMobile, follows ->
        chosenQualities(default, onMobile, follows)
    }
}

private fun qualityBySource(netease: String, youtube: String, bili: String): Map<PlaybackAudioSource, String> = mapOf(
    PlaybackAudioSource.NETEASE to netease,
    PlaybackAudioSource.YOUTUBE_MUSIC to youtube,
    PlaybackAudioSource.BILIBILI to bili
)

internal interface QualityHoldStore {
    fun load(source: PlaybackAudioSource): QualityHold?
    fun save(source: PlaybackAudioSource, hold: QualityHold)
}

/**
 * 记录丢了只会让计时从头开始，所以不需要同步写盘。
 * 比安装还早的记录是时钟没校准时写的，或从别的手机恢复来的，不能当成已经保持了很久
 */
internal class PreferencesQualityHoldStore(context: Context) : QualityHoldStore {
    private val preferences: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val installedAtMs = context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime

    override fun load(source: PlaybackAudioSource): QualityHold? {
        val stored = preferences.getString(source.name, null) ?: return null
        val since = stored.substringBefore(FIELD_SEPARATOR).toLongOrNull() ?: return null
        val qualities = stored.substringAfter(FIELD_SEPARATOR, "").split(QUALITY_SEPARATOR).filter(String::isNotBlank)
        return QualityHold(qualities.toSet(), since).takeIf { it.qualities.isNotEmpty() && since >= installedAtMs }
    }

    override fun save(source: PlaybackAudioSource, hold: QualityHold) {
        preferences.edit {
            putString(source.name, "${hold.sinceMs}$FIELD_SEPARATOR${hold.qualities.joinToString(QUALITY_SEPARATOR.toString())}")
        }
    }
}
