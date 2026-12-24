package moe.ouom.neriplayer.mod.store

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.mod.account.ModAccountCard
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.NetworkRule

@Serializable
enum class ModHalt {
    /** 反复超时或占满内存，由应用停用，用户重新打开开关即可再试 */
    @SerialName("faulty")
    Faulty,

    /** 它的内容、着色器或音效让整个应用崩溃了 */
    @SerialName("crashed")
    Crashed
}

/** 用户为一个音源单独选的音质，存的是档位的编号。留空的跟着应用的音质设置走 */
@Serializable
data class ModQualityPicks(val stream: String? = null, val cellular: String? = null, val download: String? = null) {
    fun of(use: ModQualityUse): String? = when (use) {
        ModQualityUse.Stream -> stream
        ModQualityUse.Cellular -> cellular
        ModQualityUse.Download -> download
    }

    fun with(use: ModQualityUse, level: String?): ModQualityPicks = when (use) {
        ModQualityUse.Stream -> copy(stream = level)
        ModQualityUse.Cellular -> copy(cellular = level)
        ModQualityUse.Download -> copy(download = level)
    }
}

/** 洛雪源什么时候参与播放 */
@Serializable
enum class LxMode {
    /** 平台放不了才用 */
    @SerialName("fallback")
    Fallback,

    /** 每首歌都先问洛雪源，失败再用平台自己的地址 */
    @SerialName("always")
    Always
}

/**
 * 一个已安装模组的完整状态
 *
 * [grants] 只记录用户同意过的权限。清单新增的权限不会自动出现在这里，更新模组不等于扩大授权
 */
@Serializable
data class InstalledMod(
    val manifest: ModManifest,
    val sha256: String,
    val enabled: Boolean = false,
    val grants: Set<String> = emptySet(),
    val serverHosts: List<String> = emptyList(),
    val contributions: ModContributions = ModContributions(),
    /** [contributions] 是哪个版本说的。和 [sha256] 不一样时，现在这一版还没有启动好过 */
    val declaredBy: String = "",
    val halt: ModHalt? = null,
    val haltMessage: String = "",
    /** 应用替用户停用的，还没有告诉过用户 */
    val haltNews: Boolean = false,
    val installedAt: Long = 0L,
    val updateNotice: ModUpdateNotice? = null,
    val accountName: String? = null,
    /** 登录或上一次续期的时刻，也用来认出换过账号 */
    val accountAt: Long = 0L,
    /** 用户自己登录的时刻，续期不算。同名的账号可能在两台服务器上，看名字分不出来 */
    val signedInAt: Long = 0L,
    /** 续不上了，要用户重新登录一次 */
    val accountExpired: Boolean = false,
    val accountCard: ModAccountCard = ModAccountCard(),
    /** 用户打开了的同步，见 [moe.ouom.neriplayer.mod.source.ModSync] */
    val synced: Set<String> = emptySet(),
    val lxMode: LxMode = LxMode.Fallback,
    /** 随应用附带，不能卸载；改过源码后 [edited] 为 true，可以恢复原版 */
    val bundled: Boolean = false,
    val edited: Boolean = false,
    /** 默认打开的自带模组已经替用户打开过一次，之后开还是关都听用户的 */
    val defaulted: Boolean = false,
    /** 多个模组改同一处外观时，最后打开的生效 */
    val activatedAt: Long = 0L,
    /** 用户把它交给了连进来的 AI 工具，它们可以读写这个模组 */
    val assisted: Boolean = false,
    /** 每一项权限或选项被拒绝过几次，第三次起才给“不再提示” */
    val asked: Map<String, Int> = emptyMap(),
    /** 由几个文件组成时，包里的全部路径。单个脚本时为空 */
    val files: List<String> = emptyList(),
    /** 解开以后一共多大 */
    val sizeBytes: Long = 0L,
    /** 用户选了“不再提示”的，自己打开它或在详情页恢复以前都不再问 */
    val muted: Set<String> = emptySet(),
    val quality: ModQualityPicks = ModQualityPicks(),
    /** 想要首页的模组按它从小到大排队，0 是还没排上，-1 是用户把首页要回去了，见 ModHomes */
    val homeTurn: Long = 0L,
    /** 洛雪脚本归自带的“洛雪音源”管，那边关掉或收回权限，这里同样失效 */
    @Transient val group: ModGroup? = null,
    /** 设置改过几次。改过以后，这个模组之前的回答就不一定对了 */
    @Transient val settingsRevision: Int = 0,
    /** 正在登录的那个服务器，登录完就没有了。不写盘，登录到一半应用被关掉也不会多留下一个能访问的服务器 */
    @Transient val signingInHosts: List<String> = emptyList()
) {
    val id: String get() = manifest.id
    val running: Boolean get() = switchedOn && group?.running != false

    /** 用户哪一次登录的账号，没有登录时为空。续期和改昵称都还是同一个 */
    val signIn: Long? get() = signedInAt.takeIf { accountName != null }

    /** 哪个版本、哪个账号。有一样换了，从它那里取到的内容就不再算数 */
    val contentOwner: String get() = "$sha256/$signIn"

    /** 换上了新的版本，它还没说自己有什么 */
    val awaitsStart: Boolean get() = running && declaredBy != sha256

    /** 以前的记录没有写是哪个版本说的，那时只有启动好过的才会有内容 */
    internal fun withDeclarer(): InstalledMod =
        if (declaredBy.isEmpty() && contributions != ModContributions()) copy(declaredBy = sha256) else this

    /** 有别的文件，是一个包 */
    val isPackage: Boolean get() = files.isNotEmpty()

    /** 用户自己拨的那个开关。它所属的总开关关着时，这里仍然是打开的 */
    val switchedOn: Boolean get() = enabled && halt == null

    fun isGranted(permission: ModPermission): Boolean =
        permission.id in grants && permission.id in manifest.permissions && group?.grants?.contains(permission.id) != false

    /** [news] 表示用户没在看着它，要弹窗说一声 */
    internal fun haltedBy(halt: ModHalt, message: String, news: Boolean): InstalledMod =
        copy(halt = halt, haltMessage = message.take(MAX_HALT_CHARS), haltNews = news)

    internal fun withoutHalt(): InstalledMod = copy(halt = null, haltMessage = "", haltNews = false)

    /** 当作从来没有问过这一项 */
    fun forgetting(key: String): InstalledMod =
        if (key !in asked && key !in muted) this else copy(asked = asked - key, muted = muted - key)

    /** 用户在登录表单里亲手填写的服务器也算白名单，但仍然要有联网权限 */
    fun allowedHosts(): List<NetworkRule> =
        if (!isGranted(ModPermission.Network)) emptyList()
        else (manifest.networkHosts + serverHosts + signingInHosts).mapNotNull(NetworkRule::parse)
}

private const val MAX_HALT_CHARS = 500

data class ModGroup(val running: Boolean, val grants: Set<String>)

/**
 * 正在回答某个钩子的模组。其中任何一样变了，它之前的回答就不一定对了，要重新问
 *
 * 换一个主题色之类的变化不在里面，不为它重新问
 */
data class ModAnswerer(
    val id: String, val sha256: String, val hooks: List<ModHook>, val grants: Set<String>, val account: String?, val settingsRevision: Int
)

@Serializable
data class ModUpdateNotice(val log: String, val url: String? = null)
