package moe.ouom.neriplayer.mod.audio

import java.io.IOException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModAudioProvider
import moe.ouom.neriplayer.data.model.extension.ModLyricKind
import moe.ouom.neriplayer.data.model.extension.ModLyrics
import moe.ouom.neriplayer.data.model.extension.ModNetworkException
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.extension.ModSongRefusedException
import moe.ouom.neriplayer.data.model.extension.ModSourceLevels
import moe.ouom.neriplayer.data.model.extension.ModStream
import moe.ouom.neriplayer.data.model.extension.ModUnavailableException
import moe.ouom.neriplayer.data.model.extension.ModUrlRequest
import moe.ouom.neriplayer.mod.BundledMods
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModSongs.text
import moe.ouom.neriplayer.mod.audio.stream.GivenUrls
import moe.ouom.neriplayer.mod.audio.stream.ModAnswers
import moe.ouom.neriplayer.mod.audio.stream.ModLevel
import moe.ouom.neriplayer.mod.audio.stream.ModLevels
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.runtime.ModCallException
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 播放和下载使用的模组音源。[network] 是现在用的网络，交给模组的名字见 `ModNetwork` */
class ModAudio(
    private val manager: ModManager,
    private val platforms: LxPlatforms,
    media: ModMedia,
    private val now: () -> Long = System::currentTimeMillis,
    private val network: () -> String? = { null }
) : ModAudioProvider {
    private val streams = ModStreams(media.apply { bind(manager) }, ::noting)
    private val lx = LxAudio(manager, LxSongs(platforms, now), streams, now)

    private val given = GivenUrls()

    override val revision: Int get() = manager.revision
    override val changesLyrics: Boolean get() = manager.hooks.isActive(ModHook.LoadLyrics)

    override suspend fun resolve(song: SongItem, quality: String, request: ModUrlRequest): ModStream {
        val ref = ModSongRef.from(song) ?: throw ModUnavailableException()
        manager.awaitLoaded()
        if (LxSongRef.from(song) != null) return lx.resolve(song, ModQuality.ofPreference(quality))
        val mod = usable(ref, "url") ?: throw ModUnavailableException()
        val levels = ModLevels.of(mod.contributions.source)
        return steppingDown(levels.candidates(quality)) { level -> ask(mod, ref, song, level, levels, request) }
    }

    /** 从想要的档位往下试，只有模组说这一档没有时才接着试。都没有时报第一次的原因，那是用户想要的那一档 */
    private suspend fun steppingDown(levels: List<ModLevel>, ask: suspend (ModLevel) -> ModStream): ModStream {
        val started = now()
        var first: IOException? = null
        for (level in levels.take(MAX_STEPS)) {
            try {
                return ask(level)
            } catch (refused: ModSongRefusedException) {
                first = first ?: refused
                if (!refused.tryLower) break
            } catch (missing: NoAddressException) {
                first = first ?: missing
            }
            // 每一档都答得很慢时，听歌的人等不了这么久
            if (now() - started >= STEP_MILLIS) break
        }
        throw first ?: NoAddressException()
    }

    private suspend fun ask(
        mod: InstalledMod, ref: ModSongRef, song: SongItem, level: ModLevel, levels: ModLevels, request: ModUrlRequest
    ): ModStream {
        val answer = try {
            manager.call(mod.id, "source.url", question(mod.id, song, level, request), ModPermission.Source)
        } catch (error: ModCallException) {
            throw when (error.code) {
                ModCallException.EXPIRED ->
                    ModAnswers(mod).signInExpired(error.message.takeIf { it != ModCallException.EXPIRED_MESSAGE })
                ModCallException.NETWORK -> ModNetworkException(error.message.orEmpty())
                else -> error
            }
        }
        ModAnswers(mod, noting(mod.id)).refusal(answer)?.let { throw it }
        val stream = streams.read(mod, answer, level, levels = levels) { ref.cacheKey(it.key) }
        given.remember(mod.id, stream)
        return stream
    }

    private fun question(modId: String, song: SongItem, level: ModLevel, request: ModUrlRequest) = buildJsonObject {
        put("song", ModSongs.describe(song))
        put("quality", level.id)
        put("reason", request.reason.id)
        put("network", network()?.let(::JsonPrimitive) ?: JsonNull)
        put("rejected", request.rejected?.let { given.describe(modId, it) } ?: JsonNull)
    }

    private fun usable(ref: ModSongRef, method: String): InstalledMod? = manager.find(ref.modId)?.takeIf {
        it.running && it.isGranted(ModPermission.Source) && it.contributions.source?.supports(method) == true
    }

    override fun qualityFor(song: SongItem, general: String, use: ModQualityUse): String {
        val mod = ModSongRef.from(song)?.let { manager.find(it.modId) } ?: return general
        val picked = mod.quality.of(use) ?: return general
        return ModLevels.of(mod.contributions.source).takeIf(ModLevels::named)?.find(picked)?.key ?: general
    }

    override suspend fun levelsFor(song: SongItem, general: String, use: ModQualityUse): ModSourceLevels? {
        manager.awaitLoaded()
        val mod = ModSongRef.from(song)?.let { manager.find(it.modId) }?.takeIf(InstalledMod::running) ?: return null
        val source = mod.contributions.source
        val levels = ModLevels.of(source)
        val options = levels.all.ifEmpty { ModQuality.entries.map(ModLevels::common) }.map(ModLevel::option)
        if (options.size < 2) return null
        val current = levels.candidates(qualityFor(song, general, use)).first().key
        return ModSourceLevels(mod.id, source?.name ?: mod.manifest.name, options, current)
    }

    override fun chooseQuality(song: SongItem, key: String, use: ModQualityUse) {
        val mod = ModSongRef.from(song)?.let { manager.find(it.modId) } ?: return
        val level = ModLevels.of(mod.contributions.source).takeIf(ModLevels::named)?.ofKey(key) ?: return
        manager.setQuality(mod.id, use, level.id)
    }

    override fun otherCacheKeys(song: SongItem, quality: String): List<String> {
        val ref = ModSongRef.from(song) ?: return emptyList()
        return ModLevels.of(manager.find(ref.modId)?.contributions?.source).others(quality).map(ref::cacheKey)
    }

    override fun worksOffline(song: SongItem): Boolean =
        ModSongRef.from(song)?.let { manager.find(it.modId) }?.isGranted(ModPermission.LocalNetwork) == true

    override fun canReplace(song: SongItem, unavailable: Boolean): Boolean {
        val hooked = manager.hooks.isActive(ModHook.ResolvePlayback)
        if (!hooked && !lx.canReplace(unavailable)) return false
        return when (ModSongs.sourceOf(song)) {
            ModSongs.SOURCE_NETEASE -> true
            ModSongs.SOURCE_BILIBILI, ModSongs.SOURCE_YOUTUBE -> hooked
            else -> false
        }
    }

    override suspend fun replace(song: SongItem, quality: String, unavailable: Boolean): ModStream? =
        withTimeoutOrNull(REPLACE_TIMEOUT_MILLIS) {
            val wanted = ModQuality.ofPreference(quality)
            askHooks(song, wanted, unavailable)
                ?: if (ModSongs.sourceOf(song) == ModSongs.SOURCE_NETEASE) lx.replace(song, wanted, unavailable) else null
        }

    private suspend fun askHooks(song: SongItem, wanted: ModQuality, unavailable: Boolean): ModStream? {
        if (!manager.hooks.isActive(ModHook.ResolvePlayback)) return null
        val question = buildJsonObject {
            put("song", ModSongs.describe(song))
            put("quality", wanted.id)
            put("reason", if (unavailable) "unavailable" else "play")
        }
        return manager.hooks.firstAnswer(ModHook.ResolvePlayback, question, ATTEMPT_TIMEOUT_MILLIS) { modId, answer ->
            manager.find(modId)?.let { mod ->
                streams.read(mod, answer, ModLevels.common(wanted)) { "mod-replace-$modId-${ModSongs.identity(song)}-${it.key}" }
            }
        }
    }

    override suspend fun lyrics(song: SongItem): ModLyrics? {
        LxSongRef.from(song)?.let { ref ->
            return attempt(BundledMods.LX_HOST, "lyric") { platforms.lyrics(ref.platform, ref.id, song) }
        }
        val ref = ModSongRef.from(song) ?: return null
        val mod = usable(ref, "lyric") ?: return null
        val question = buildJsonObject { put("song", ModSongs.describe(song)) }
        val answer = attempt(mod.id, "lyric") {
            manager.call(mod.id, "source.lyric", question, ModPermission.Source)
        } as? JsonObject ?: return null
        val lyric = answer.text("lyric")?.takeIf(String::isNotBlank) ?: return null
        return ModLyrics(lyric, answer.text("translated"), answer.text("romanized"))
    }

    override suspend fun changeLyrics(song: SongItem, kind: ModLyricKind, text: String): String? {
        val original = buildJsonObject {
            put("song", ModSongs.describe(song))
            put("kind", kind.id)
            put("lyric", text)
        }
        val changed = manager.hooks.transform(ModHook.LoadLyrics, original, ATTEMPT_TIMEOUT_MILLIS) { current, answer ->
            val lyric = if (answer is JsonObject) answer["lyric"] else answer
            if (lyric !is JsonPrimitive || lyric == JsonNull) current
            else JsonObject((current as JsonObject) + ("lyric" to JsonPrimitive(lyric.contentOrNull.orEmpty())))
        }
        return if (changed === original) null else (changed as JsonObject).text("lyric")
    }

    private fun noting(modId: String): (String) -> Unit = { manager.logs.append(modId, 'w', it) }

    private suspend fun <T : Any> attempt(modId: String, what: String, action: suspend () -> T?): T? = try {
        action()
    } catch (error: IOException) {
        manager.logs.append(modId, 'w', "$what: ${error.message}")
        null
    }

    private companion object {
        const val ATTEMPT_TIMEOUT_MILLIS = 15_000L
        const val REPLACE_TIMEOUT_MILLIS = 30_000L

        /** 往下试的档位不超过这么多，也不超过这么久 */
        const val MAX_STEPS = 5
        const val STEP_MILLIS = 20_000L
    }
}
