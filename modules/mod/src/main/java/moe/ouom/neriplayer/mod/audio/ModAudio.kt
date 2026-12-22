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
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.extension.ModStream
import moe.ouom.neriplayer.data.model.extension.ModUnavailableException
import moe.ouom.neriplayer.mod.BundledMods
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModSongs.text
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 播放和下载使用的模组音源 */
class ModAudio(
    private val manager: ModManager,
    private val platforms: LxPlatforms,
    media: ModMedia,
    now: () -> Long = System::currentTimeMillis
) : ModAudioProvider {
    private val streams = ModStreams(media.apply { bind(manager) })
    private val lx = LxAudio(manager, LxSongs(platforms, now), streams, now)

    override val revision: Int get() = manager.revision
    override val changesLyrics: Boolean get() = manager.hooks.isActive(ModHook.LoadLyrics)

    override suspend fun resolve(song: SongItem, quality: String): ModStream {
        val ref = ModSongRef.from(song) ?: throw ModUnavailableException()
        manager.awaitLoaded()
        if (LxSongRef.from(song) != null) return lx.resolve(song, ModQuality.ofPreference(quality))
        val mod = usable(ref, "url") ?: throw ModUnavailableException()
        val wanted = supportedQuality(mod, ModQuality.ofPreference(quality))
        val answer = manager.call(mod.id, "source.url", buildJsonObject {
            put("song", ModSongs.describe(song))
            put("quality", wanted.id)
        }, ModPermission.Source)
        return streams.read(mod, answer, wanted) { ref.cacheKey(it.key) }
    }

    private fun usable(ref: ModSongRef, method: String): InstalledMod? = manager.find(ref.modId)?.takeIf {
        it.running && it.isGranted(ModPermission.Source) && it.contributions.source?.supports(method) == true
    }

    private fun supportedQuality(mod: InstalledMod, wanted: ModQuality): ModQuality {
        val declared = mod.contributions.source?.qualities.orEmpty()
        if (declared.isEmpty()) return wanted
        return ModQuality.candidates(wanted) { it.id in declared }.firstOrNull() ?: wanted
    }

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
                streams.read(mod, answer, wanted) { "mod-replace-$modId-${ModSongs.identity(song)}-${it.key}" }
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

    private suspend fun <T : Any> attempt(modId: String, what: String, action: suspend () -> T?): T? = try {
        action()
    } catch (error: IOException) {
        manager.logs.append(modId, 'w', "$what: ${error.message}")
        null
    }

    private companion object {
        const val ATTEMPT_TIMEOUT_MILLIS = 15_000L
        const val REPLACE_TIMEOUT_MILLIS = 30_000L
    }
}
