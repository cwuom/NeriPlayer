package moe.ouom.neriplayer.core.roaming

import java.lang.ref.SoftReference
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.displayCoverUrl
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.SystemLocalPlaylists
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.data.roaming.RoamingCatalog
import moe.ouom.neriplayer.data.roaming.isConclusive
import moe.ouom.neriplayer.data.roaming.of
import moe.ouom.neriplayer.data.roaming.roamingRest
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.playback.TrackInsightSourcePolicy
import moe.ouom.neriplayer.platform.youtube.settings.YouTubeContentSettings
import moe.ouom.neriplayer.platform.youtube.settings.visiblePlaylistSongs

/** 可以拿来漫游的一个歌单；[key] 会存盘 */
internal data class RoamingSource(val key: String, val name: String, val songs: List<SongItem>, val cover: String? = null)

/** 记录库里的分析结果 */
internal class RoamingInsights(val moods: Map<String, TrackMood>, val played: List<Pair<String, SongItem>>)

/** 把歌单和分析结果对上，给出某个范围里能漫游的歌；两边有变化都会再给一次 */
internal class LocalRoamingLibrary(val sources: Flow<List<RoamingSource>>, private val insights: Flow<RoamingInsights>) {
    private class Kept(val chosen: Set<String>, val catalog: RoamingCatalog<SongItem>)

    /** 一万首歌约占 6 MB。离开漫游页以后只是留着省得重算，内存不够时随时可以丢 */
    @Volatile
    private var last = SoftReference<Kept>(null)

    /** 上次给出的 [catalog]。从详情回来时先用它，不然列表要从空的重新长出来，滚动位置也没了 */
    fun latest(chosen: Set<String>): RoamingCatalog<SongItem>? = last.get()?.takeIf { it.chosen == chosen }?.catalog

    /** [chosen] 为空是所有歌；选过的歌单都删掉了也当作没选。歌单和封面也都算好了 */
    fun catalog(chosen: Set<String>): Flow<RoamingCatalog<SongItem>> = flow {
        var shown: RoamingCatalog<SongItem>? = null
        combine(sources, insights, ::Pair).conflate().collect { (sources, insights) ->
            val started = TimeSource.Monotonic.markNow()
            val built = build(chosen, sources, insights)
            // 记录库改的多半是别的歌，回到这一页时也多半没变。给原来那份，歌单不用重算，界面也不用重画
            val catalog = latest(chosen)?.takeIf { it.hasSameSongs(built) } ?: built.also {
                it.prepare()
                last = SoftReference(Kept(chosen, it))
            }
            if (catalog !== shown) {
                shown = catalog
                emit(catalog)
            }
            delay(roamingRest(started.elapsedNow()))
        }
    }.flowOn(Dispatchers.Default)

    /** 补歌时用，不算歌单 */
    suspend fun current(chosen: Set<String>): RoamingCatalog<SongItem> = withContext(Dispatchers.Default) {
        build(chosen, sources.first(), insights.first())
    }

    /** 上次归过类的歌不用再归一次，预处理时只多出几首新的 */
    private fun build(chosen: Set<String>, sources: List<RoamingSource>, insights: RoamingInsights): RoamingCatalog<SongItem> {
        val picked = sources.filter { it.key in chosen }
        val known = last.get()?.catalog
        return if (picked.isEmpty()) {
            RoamingCatalog.of(sources.flatMap { it.songs }, insights.moods, insights.played, known)
        } else {
            RoamingCatalog.of(picked.flatMap { it.songs }, insights.moods, known = known)
        }
    }

    /** 每个歌单分析过几首 */
    fun coverage(): Flow<List<RoamingSourceCoverage>> = combine(sources, insights, ::Pair).conflate().transform { (sources, insights) ->
        val started = TimeSource.Monotonic.markNow()
        val covered = sources.map { source ->
            val songs = source.songs.distinctBy { it.stableKey() }
            val remaining = songs.filterNot { insights.moods[it.stableKey()]?.isConclusive == true }
            RoamingSourceCoverage(source.key, source.name, songs.size - remaining.size, songs.size, remaining, source.cover)
        }
        emit(covered)
        delay(roamingRest(started.elapsedNow()))
    }.flowOn(Dispatchers.Default)

    companion object {
        fun create(): LocalRoamingLibrary {
            val context = AppContainer.applicationContext
            val sources = combine(
                LocalPlaylistRepository.getInstance(context).playlists,
                FavoritePlaylistRepository.getInstance(context).favorites,
                YouTubeContentSettings.preferences
            ) { playlists, favorites, content ->
                val own = playlists.map {
                    RoamingSource("local:${it.id}", SystemLocalPlaylists.displayName(it.id, it.name, context) ?: it.name, it.songs, it.displayCoverUrl())
                }
                val saved = favorites.filterNot { it.isDeleted }.map { RoamingSource("saved:${it.source}:${it.id}", it.name, it.songs, it.coverUrl) }
                (own + saved).map { it.copy(songs = content.visiblePlaylistSongs(it.songs)) }.filter { it.songs.isNotEmpty() }
            }
            return LocalRoamingLibrary(sources, insights())
        }

        private fun insights(): Flow<RoamingInsights> {
            val repository = AppContainer.trackInsightRepo
            val preferred: Flow<InsightSource> = AppContainer.settingsRepo.settingFlow(AutoSettingsSchema.playback.trackInsightSource)
                .map(TrackInsightSourcePolicy::fromStorage).distinctUntilChanged()
            // 每次订阅都重新问一次：这份数据流一直留着，数据库重新打开以后不能还盯着旧的
            val changes = flow { emitAll(repository.observeChanges()) }
            return combine(changes, preferred) { _, source -> source }.conflate().transform { source ->
                val started = TimeSource.Monotonic.markNow()
                val names = AppContainer.onlineSongInfo
                val played = repository.readPlayedWithMood().map { (key, song) -> key to names.latest(song, key) }
                emit(RoamingInsights(repository.readAllMoods(source), played))
                // 预处理时每算完一首都会写一次，曲库越大歇得越久
                delay(roamingRest(started.elapsedNow()))
            }.flowOn(Dispatchers.IO)
        }
    }
}

/** 一个歌单分析到哪了；[remaining] 是还没分析的歌 */
internal data class RoamingSourceCoverage(
    val key: String, val name: String, val analyzed: Int, val total: Int, val remaining: List<SongItem>, val cover: String? = null
)
