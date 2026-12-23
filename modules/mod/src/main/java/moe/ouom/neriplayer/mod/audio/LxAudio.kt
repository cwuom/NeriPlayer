package moe.ouom.neriplayer.mod.audio

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.extension.ModStream
import moe.ouom.neriplayer.data.model.extension.ModUnavailableException
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.stream.ModLevel
import moe.ouom.neriplayer.mod.audio.stream.ModLevels
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.LxMode

/**
 * 向导入的洛雪脚本要播放地址
 *
 * 脚本背后的服务器时快时慢，某个音质常常问了没有回音。这里不逐个干等：
 * 一种问法一秒半没有回音，下一种也开始问，谁先给出能用的就用谁
 */
internal class LxAudio(
    private val manager: ModManager,
    private val songs: LxSongs,
    private val streams: ModStreams,
    private val now: () -> Long
) {
    private class Attempt(val mod: InstalledMod, val platform: LxPlatform, val quality: ModQuality) {
        val key = "${mod.id} ${platform.id} ${quality.lx}"
    }

    private val shared = SharedWork<ModStream>(manager.scope, LINGER_MILLIS)
    private val slow = SlowAttempts(now)

    fun canReplace(unavailable: Boolean): Boolean = manager.mods.value.any { it.isUsable(unavailable) }

    /** 平台自己还没试过时只等几秒，免得脚本慢了反而拖住本来就能放的歌 */
    suspend fun replace(song: SongItem, wanted: ModQuality, unavailable: Boolean): ModStream? {
        val attempts = attempts(song, wanted) { it.isUsable(unavailable) }
        if (attempts.isEmpty()) return null
        return ask(song, wanted, attempts, if (unavailable) LAST_CHANCE_MILLIS else FIRST_CHANCE_MILLIS)
    }

    /** 从探索页搜到的 QQ 音乐、酷狗歌曲，只能靠脚本播放 */
    suspend fun resolve(song: SongItem, wanted: ModQuality): ModStream {
        val attempts = attempts(song, wanted) { it.isUsable(unavailable = true) }
        if (attempts.isEmpty()) throw ModUnavailableException()
        return ask(song, wanted, attempts, LAST_CHANCE_MILLIS)
            ?: throw IOException("no address from ${attempts.first().mod.manifest.name}")
    }

    private fun InstalledMod.isUsable(unavailable: Boolean): Boolean =
        running && contributions.lxSources.isNotEmpty() && isGranted(ModPermission.Source) &&
            (unavailable || lxMode == LxMode.Always)

    /**
     * 歌曲本来所在的平台优先，编号直接能用。同一个来源里从想要的音质往下排
     *
     * 有几个来源时交错着排，第一个来源整个没有回音，也不用等它把每种音质都试完
     */
    private fun attempts(song: SongItem, wanted: ModQuality, usable: (InstalledMod) -> Boolean): List<Attempt> {
        val home = songs.home(song) ?: return emptyList()
        val mods = manager.mods.value.filter(usable)
        val routes = LxPlatform.entries.sortedBy { it != home }.flatMap { platform ->
            mods.mapNotNull { mod ->
                val declared = mod.contributions.lxSources[platform.id]?.qualities ?: return@mapNotNull null
                ModQuality.candidates(wanted) { it.lx in declared }.map { Attempt(mod, platform, it) }
            }
        }
        val interleaved = routes.flatMapIndexed { route, attempts -> attempts.mapIndexed { step, attempt -> route + step to attempt } }
            .sortedBy { it.first }.map { it.second }
        return interleaved.sortedBy { slow.isSlow(it.key) }
    }

    private suspend fun ask(song: SongItem, wanted: ModQuality, attempts: List<Attempt>, timeoutMillis: Long): ModStream? {
        val scripts = attempts.map { it.mod.sha256 }.distinct().sorted()
        return shared.await("${ModSongs.identity(song)}|$wanted|$scripts", timeoutMillis) {
            firstAnswer(attempts, PACE) { ask(it, song) }
        }
    }

    private suspend fun ask(attempt: Attempt, song: SongItem): ModStream? {
        val id = songs.idOn(attempt.platform, song) ?: return null
        val started = now()
        try {
            val answer = manager.call(attempt.mod.id, "lx.request", question(attempt, song, id), ModPermission.Source, ATTEMPT_TIMEOUT_MILLIS)
            slow.answered(attempt.key)
            return streams.read(attempt.mod, answer, ModLevels.common(attempt.quality), attempt.platform.id) { cacheKey(attempt, song, it) }
        } catch (cancelled: CancellationException) {
            noticeSlow(attempt, started)
            throw cancelled
        } catch (error: IOException) {
            noticeSlow(attempt, started)
            manager.logs.append(attempt.mod.id, 'w', "${attempt.platform.id} ${attempt.quality.lx}: ${error.message}")
            return null
        }
    }

    private fun cacheKey(attempt: Attempt, song: SongItem, quality: ModLevel): String =
        ModSongRef.from(song)?.cacheKey(quality.key)
            ?: "mod-lx-${attempt.platform.id}-${ModSongs.identity(song)}-${quality.key}"

    private fun noticeSlow(attempt: Attempt, started: Long) {
        if (now() - started >= SLOW_MILLIS) slow.gaveUp(attempt.key)
    }

    private fun question(attempt: Attempt, song: SongItem, id: LxSongId): JsonObject = buildJsonObject {
        val declared = attempt.mod.contributions.lxSources.getValue(attempt.platform.id).qualities
        put("source", attempt.platform.id)
        put("action", "musicUrl")
        putJsonObject("info") {
            put("type", attempt.quality.lx)
            put("musicInfo", LxMusicInfo.build(attempt.platform, song, id, declared))
        }
    }

    private companion object {
        val PACE = AttemptPace(patienceMillis = 1_500L, graceMillis = 700L, parallel = 6)
        const val SLOW_MILLIS = 2_000L

        /** 和洛雪给脚本的时间一样 */
        const val ATTEMPT_TIMEOUT_MILLIS = 20_000L
        const val FIRST_CHANCE_MILLIS = 5_000L
        const val LAST_CHANCE_MILLIS = 30_000L
        const val LINGER_MILLIS = 10_000L
    }
}
