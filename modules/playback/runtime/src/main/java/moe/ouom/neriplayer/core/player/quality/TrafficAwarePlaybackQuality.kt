package moe.ouom.neriplayer.core.player.quality

import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.forSource
import moe.ouom.neriplayer.data.settings.playback.normalizeMobileDataBiliAudioQuality
import moe.ouom.neriplayer.data.settings.playback.normalizeMobileDataNeteaseAudioQuality
import moe.ouom.neriplayer.data.settings.playback.normalizeMobileDataYouTubeAudioQuality
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModAudioProvider
import moe.ouom.neriplayer.data.model.extension.ModGate
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.data.model.extension.isModSong
import moe.ouom.neriplayer.data.traffic.currentTrafficNetworkType
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.runtime.quality.PlaybackQualityOwner
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.mods.ModQualityChoice
import moe.ouom.neriplayer.core.player.url.listenTogetherQualityRank

internal class TrafficAwarePlaybackQuality(
    private val engine: PlayerEngineHandles,
    private val playerPreferences: PlayerPreferencesOwner,
    private val qualityOwner: PlaybackQualityOwner,
    private val casting: () -> Boolean = { DlnaCastManager.isCastingActive() },
    modGate: () -> ModGate? = { PlayerDependencies.repositories.modGate },
    private val modAudio: () -> ModAudioProvider? = { PlayerDependencies.repositories.modAudio }
) {
    private val chosenByMods = ModQualityChoice(modGate)

    /** 正在替别的歌做准备。模组选的音质只管正在放的这一首，不能用到下一首身上 */
    private val preparing = ThreadLocal<Boolean>()

    /** 提前准备下一首时，在 [prepare] 里问到的都是照设置会用的音质 */
    suspend fun <T> forNextSong(prepare: suspend () -> T): T = withContext(preparing.asContextElement(true)) { prepare() }

    fun <T> readForNextSong(read: () -> T): T {
        val before = preparing.get()
        preparing.set(true)
        return try {
            read()
        } finally {
            preparing.set(before)
        }
    }

    /** 用户自己选了音质，模组给这首歌选的不再算数。返回刚才用的是不是模组选的 */
    fun forgetModChoice(): Boolean = chosenByMods.forget()

    /** 投屏时不问模组，本机播放时得到的回答也不能带过去 */
    private fun chosenByMod(source: PlaybackAudioSource): String? =
        if (preparing.get() == true || casting()) null else chosenByMods.keyFor(source, qualityOwner.preferredKeys.value)

    /** 正在放的这首歌用的是模组选的音质，不是用户的设置 */
    fun isChosenByMod(source: PlaybackAudioSource): Boolean = chosenByMod(source) != null

    /** 开始放 [song] 之前调用。[asks] 为 false 时只清掉上一首留下的选择 */
    suspend fun chooseFor(song: SongItem, asks: Boolean) {
        if (!engine.isApplicationInitialized()) return
        chosenByMods.choose(song, asks, qualityOwner.preferredKeys.value, ::usualQuality) { engine.application.currentTrafficNetworkType() }
    }

    private fun usualQuality(source: PlaybackAudioSource): String =
        resolveTrafficAwareQuality(source, qualityOwner.preferredKeys.value.forSource(source).orEmpty())

    fun effectiveNeteaseQuality(): String {
        return resolveTrafficAwareQuality(
            source = PlaybackAudioSource.NETEASE,
            defaultQuality = qualityOwner.neteasePreferredQuality
        )
    }

    /** 模组的歌可以单独选过音质，其他的和网易云用同一档。钩子刚为这首歌选过时听钩子的 */
    fun effectiveQualityFor(song: SongItem): String {
        val general = effectiveNeteaseQuality()
        if (!song.isModSong() || chosenByMod(PlaybackAudioSource.NETEASE) != null) return general
        return modAudio()?.qualityFor(song, general, modQualityUse()) ?: general
    }

    /** 用户在播放页上换的音质，记在现在这种网络上 */
    fun chooseForMod(song: SongItem, key: String) {
        chosenByMods.forget()
        modAudio()?.chooseQuality(song, key, modQualityUse())
    }

    private fun modQualityUse(): ModQualityUse = if (usesDefaultQuality()) ModQualityUse.Stream else ModQualityUse.Cellular

    private fun usesDefaultQuality(): Boolean =
        !engine.isApplicationInitialized() || playerPreferences.quality.mobileDataFollowDefaultAudioQuality ||
            engine.application.currentTrafficNetworkType() == TrafficNetworkType.WIFI

    fun effectiveYouTubeQuality(): String {
        return resolveTrafficAwareQuality(
            source = PlaybackAudioSource.YOUTUBE_MUSIC,
            defaultQuality = qualityOwner.youtubePreferredQuality
        )
    }

    fun effectiveBiliQuality(): String {
        return resolveTrafficAwareQuality(
            source = PlaybackAudioSource.BILIBILI,
            defaultQuality = qualityOwner.biliPreferredQuality
        )
    }

    /**
     * 除了正在用的 [selected]，缓存里还能直接拿来放的音质。
     * 流量和默认音质分开设置时，同一首歌可能只缓存了另一档：放它不花流量，不低于 [selected] 就用；
     * 断网时低一些也比放不出来好，这时传 [lowerToo]
     */
    fun otherPlayableQualities(source: PlaybackAudioSource, selected: String, lowerToo: Boolean): List<String> {
        val chosen = when (source) {
            // 模组的歌按网易云的音质设置取
            PlaybackAudioSource.NETEASE, PlaybackAudioSource.MOD -> chosenQualities(
                qualityOwner.neteasePreferredQuality,
                normalizeMobileDataNeteaseAudioQuality(playerPreferences.quality.mobileDataNeteaseAudioQuality)
            )
            PlaybackAudioSource.YOUTUBE_MUSIC -> chosenQualities(
                qualityOwner.youtubePreferredQuality,
                normalizeMobileDataYouTubeAudioQuality(playerPreferences.quality.mobileDataYouTubeAudioQuality)
            )
            PlaybackAudioSource.BILIBILI -> chosenQualities(
                qualityOwner.biliPreferredQuality,
                normalizeMobileDataBiliAudioQuality(playerPreferences.quality.mobileDataBiliAudioQuality)
            )
            PlaybackAudioSource.LOCAL, PlaybackAudioSource.SUBSONIC -> return emptyList()
        }
        val scale = if (source == PlaybackAudioSource.MOD) PlaybackAudioSource.NETEASE else source
        val selectedRank = listenTogetherQualityRank(scale, selected) ?: return emptyList()
        return chosen.filter { quality ->
            val rank = listenTogetherQualityRank(scale, quality) ?: return@filter false
            rank != selectedRank && (lowerToo || rank > selectedRank)
        }
    }

    private fun chosenQualities(defaultQuality: String, mobileQuality: String): List<String> =
        if (playerPreferences.quality.mobileDataFollowDefaultAudioQuality) {
            listOf(defaultQuality)
        } else {
            listOf(defaultQuality, mobileQuality).distinct()
        }

    private fun resolveTrafficAwareQuality(
        source: PlaybackAudioSource,
        defaultQuality: String
    ): String {
        if (!engine.isApplicationInitialized()) {
            return defaultQuality
        }
        chosenByMod(source)?.let { return it }
        if (usesDefaultQuality()) return defaultQuality

        return when (source) {
            PlaybackAudioSource.NETEASE ->
                normalizeMobileDataNeteaseAudioQuality(playerPreferences.quality.mobileDataNeteaseAudioQuality)
            PlaybackAudioSource.YOUTUBE_MUSIC ->
                normalizeMobileDataYouTubeAudioQuality(playerPreferences.quality.mobileDataYouTubeAudioQuality)
            PlaybackAudioSource.BILIBILI ->
                normalizeMobileDataBiliAudioQuality(playerPreferences.quality.mobileDataBiliAudioQuality)
            else -> defaultQuality
        }
    }
}
