package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import moe.ouom.neriplayer.data.model.extension.ModAction
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.kmp.app.LinkContent
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.stream.ModLevels
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.source.ModCollections
import moe.ouom.neriplayer.mod.source.ModLinked
import moe.ouom.neriplayer.mod.source.ModLinks
import moe.ouom.neriplayer.mod.source.ModSync
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.platform.playlistimport.link.extractPlaylistImportUrls

/** 每个音源都能分别打开的同步：喜欢的歌、听过的歌 */
enum class ModSyncKind { LIKES, PLAYS }

data class ModSyncChoice(val kind: ModSyncKind, val isOn: Boolean)

/** 音质用在哪里，可以分开选 */
enum class ModQualityPlace { WIFI, CELLULAR, DOWNLOAD }

/** 一档音质。[title] 是模组起的名字，没有起时是四个通用档位里的 [quality]，由界面翻译 */
data class ModLevelChoice(val id: String, val title: String?, val detail: String?, val quality: AudioQuality?)

/** 一个自己分了音质的音源。[picked] 里没有的那几处跟着应用的设置 */
data class ModQualityChoice(val modId: String, val name: String, val levels: List<ModLevelChoice>, val picked: Map<ModQualityPlace, String>)

/** 提示旁边的按钮。[title] 为空时由界面按要做的事取名 */
class ModFollow internal constructor(internal val action: ModAction) {
    val title: String? get() = action.title
    val isLogin: Boolean get() = action.login
}

/** 用户对模组平台上的内容做的事：收藏、分享、打开链接，以及要不要同步到平台账号 */
class ModSourceDeeds internal constructor(
    private val manager: ModManager, private val songs: SongBridge, private val screen: HostScreen, private val sounds: ModSounds,
    private val work: CoroutineScope, private val ui: CoroutineScope,
    /** 正在放的歌要按新选的音质重新取地址 */
    private val onQualityChanged: (ModQualityPlace) -> Unit
) {
    private val links = ModLinks(manager)
    private val collections = ModCollections(manager)

    // region 分享和链接

    fun canLink(collection: CollectionRef): Boolean = collection.modTarget()?.let(links::canLink) == true

    /** 模组给的网址。问不到或者等太久时返回 null，照样分享歌名 */
    @Throws(CancellationException::class)
    suspend fun link(song: Song): String? = ModTarget.of(songs.look(song))?.let { linkOf(it) }

    @Throws(CancellationException::class)
    suspend fun link(collection: CollectionRef): String? = collection.modTarget()?.let { linkOf(it) }

    private suspend fun linkOf(target: ModTarget): String? = try {
        if (links.canLink(target)) withTimeoutOrNull(LINK_MILLIS) { links.link(target) } else null
    } catch (error: IOException) {
        note(target.modId, "link", error)
        null
    }

    /** 内置平台都不认的链接问问模组。只交出链接本身，贴进来的其他文字不给它看 */
    internal suspend fun open(text: String): LinkContent? {
        val url = extractPlaylistImportUrls(text).firstOrNull(links::recognizes) ?: return null
        return modGuarded {
            when (val found = links.open(url)) {
                null -> null
                is ModLinked.Track -> songs.song(found.song)?.let { LinkContent(it, null) }
                is ModLinked.Collection -> found.target.ref()?.let { LinkContent(null, it) }
            }
        }
    }

    // endregion

    // region 收藏

    /** 应用里已经改好了，再告诉平台。用户自己的歌单不用告诉；平台那边没成时提示一句，应用里的照样算数 */
    internal suspend fun tellSaved(collection: CollectionRef, saved: Boolean) {
        val target = collection.modTarget()?.takeIf { !collection.isEditable && collections.canSave(it) } ?: return
        try {
            collections.save(target, saved)
        } catch (error: IOException) {
            failed(target.modId, "save", error, ModNoticeKind.NOT_SAVED)
        }
    }

    // endregion

    // region 同步

    fun setSynced(modId: String, kind: ModSyncKind, isOn: Boolean) = manager.setSynced(modId, ModSync.entries[kind.ordinal], isOn)

    // endregion

    // region 音质

    /** 只有起过自己名字的才列出来，用四个通用档位的一直跟着应用的设置 */
    fun observeQualities(onChange: (List<ModQualityChoice>) -> Unit): Subscription = Subscription(ui.launch {
        manager.mods.map { mods -> mods.mapNotNull(::qualityOf) }.distinctUntilChanged().collect { onChange(it) }
    })

    private fun qualityOf(mod: InstalledMod): ModQualityChoice? {
        val source = mod.contributions.source?.takeIf { mod.running && mod.isGranted(ModPermission.Source) } ?: return null
        val levels = ModLevels.of(source).takeIf(ModLevels::named) ?: return null
        val picked = ModQualityPlace.entries.mapNotNull { place -> levels.find(mod.quality.of(place.use))?.let { place to it.id } }.toMap()
        return ModQualityChoice(mod.id, source.name, levels.all.map { ModLevelChoice(it.id, it.title, it.detail, qualitiesForMods[it.key]) }, picked)
    }

    /** [level] 为空时跟着应用的设置 */
    fun setQuality(modId: String, place: ModQualityPlace, level: String?) {
        manager.setQuality(modId, place.use, level)
        onQualityChanged(place)
    }

    // endregion

    // region 提示旁边的按钮

    /** 这首歌最近一次放不了时，来源在原因旁边给的按钮 */
    fun follow(song: Song): ModFollow? = sounds.action(song)

    fun run(follow: ModFollow) {
        val action = follow.action
        val url = action.url
        when {
            action.login -> screen.signIn(action.modId)
            url != null -> work.launch { screen.open(nameOf(action.modId), url) }
            else -> screen.openPage(action.modId, ModPageTarget(action.page.orEmpty(), paramsOf(action.params)))
        }
    }

    // endregion

    internal fun failed(modId: String, what: String, error: Throwable, kind: ModNoticeKind) {
        note(modId, what, error)
        if (error.isDeclined) return
        val trouble = (error as? NeriException)?.let { it.trouble ?: ModTrouble(ModTroubleKind.OTHER) } ?: troubleOf(error)
        screen.say(ModNotice(kind, nameOf(modId), trouble = trouble))
    }

    private fun note(modId: String, what: String, error: Throwable) =
        manager.logs.append(modId, 'e', "$what failed: ${error.message.orEmpty()}")

    private fun nameOf(modId: String): String = manager.find(modId)?.let { it.contributions.source?.name ?: it.manifest.name }.orEmpty()

    private fun paramsOf(text: String?): JsonObject = text?.let { Json.parseToJsonElement(it) as? JsonObject } ?: JsonObject(emptyMap())

    private companion object {
        const val LINK_MILLIS = 5_000L
    }
}

internal val ModQualityPlace.use: ModQualityUse get() = ModQualityUse.entries[ordinal]

internal fun InstalledMod.syncChoices(): List<ModSyncChoice> =
    ModSync.entries.filter { it.offeredBy(this) }.map { ModSyncChoice(ModSyncKind.entries[it.ordinal], it.chosenIn(this)) }

/** 电台停了是因为平台一首也没给、给的都在「不喜欢」名单里，还是真的出了错 */
internal val NeriException.stationNotice: ModNoticeKind
    get() = when (kind) {
        ErrorKind.UNAVAILABLE -> ModNoticeKind.RADIO_EMPTY
        ErrorKind.DISLIKED -> ModNoticeKind.RADIO_DISLIKED
        else -> ModNoticeKind.FAILED
    }
