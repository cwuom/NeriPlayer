package moe.ouom.neriplayer.kmp.mod

import kotlin.math.abs
import moe.ouom.neriplayer.mod.BundledMods
import moe.ouom.neriplayer.mod.consent.ModWish
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModIconLayer
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModPermissionRisk
import moe.ouom.neriplayer.mod.manifest.NetworkRule
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.LxMode
import moe.ouom.neriplayer.mod.ModInstallPreview

/** 24×24 画布上的一层，先缩放、旋转，再平移。[stroke] 是线宽，0 表示填充 */
data class ModShape(
    val path: String, val color: String?, val stroke: Double, val alpha: Double, val x: Double, val y: Double, val scale: Double, val rotate: Double, val isEvenOdd: Boolean
) {
    internal companion object {
        fun of(layer: ModIconLayer) = ModShape(
            layer.path, layer.color, layer.stroke?.toDouble() ?: 0.0, layer.alpha.toDouble(), layer.x.toDouble(), layer.y.toDouble(),
            layer.scale.toDouble(), layer.rotate.toDouble(), layer.evenOdd
        )
    }
}

/** 模组的一页。[link] 用来打开它 */
data class ModPageEntry(val link: ModPageLink, val title: String, val detail: String, val shapes: List<ModShape>)

/** 列表里代表一个模组的小方块：有图标画图标，没有就写名字的第一个字。[hue] 只取色相，深浅跟着主题 */
data class ModLook(val initial: String, val hue: Double, val shapes: List<ModShape>)

/** 一项权限。文字由界面按 [id] 给出 */
data class ModRight(
    val id: String, val isGranted: Boolean, val isRisky: Boolean,
    /** 更新以后才多出来的 */
    val isNew: Boolean,
    /** iOS 版还做不到，开了也没有效果，所以不让打开 */
    val isUnsupported: Boolean
)

/** 登录表单的一格。[kind] 是 text、password 或 server */
data class ModLoginInput(val key: String, val title: String, val kind: String, val placeholder: String)

data class ModLogin(
    val sourceName: String, val hint: String, val inputs: List<ModLoginInput>, val hasForm: Boolean, val hasCode: Boolean, val webAddress: String?,
    /** 这些 Cookie 都出现就算登录好了，空着时由用户点完成 */
    val doneCookies: List<String>,
    val accountName: String?, val isExpired: Boolean
)

/** 用户选了“不再提示”的一项。[right] 是权限编号，空着时是模组自己的选项，叫 [title] */
data class ModMuted(val key: String, val right: String?, val title: String)

data class ModInfo(
    val id: String, val name: String, val version: String, val author: String, val summary: String, val homepage: String,
    /** 洛雪脚本，归“洛雪音源”管 */
    val isScript: Boolean,
    /** 自带的“洛雪音源” */
    val isScriptHost: Boolean,
    val isBundled: Boolean, val isEdited: Boolean, val isOn: Boolean, val isRunning: Boolean,
    /** 反复出错被停用时的原因 */
    val haltReason: String?,
    val canCheckUpdate: Boolean, val updateNotice: String?, val updateLink: String?,
    val look: ModLook, val rights: List<ModRight>, val hosts: List<String>, val hasSettings: Boolean, val login: ModLogin?,
    /** 每首歌都先问洛雪源，只对“洛雪音源”有意义 */
    val asksScriptsFirst: Boolean,
    val muted: List<ModMuted>,
    /** 现在能打开的页面 */
    val pages: List<ModPageEntry>,
    /** 能和平台账号同步的，开没开着都列出来 */
    val syncs: List<ModSyncChoice>,
    /** 由几个文件组成，单个脚本时是 0 */
    val fileCount: Int, val sizeBytes: Long
)

/** 等用户看过再装的一份脚本 */
class ModCandidate internal constructor(internal val preview: ModInstallPreview) {
    val info: ModInfo = preview.manifest.let { manifest ->
        val installed = preview.installed
        manifest.info(
            rights = manifest.rights(ticked(preview)) { installed != null && it in preview.newPermissions }, isOn = installed?.switchedOn ?: true
        )
    }
    val isUpdate: Boolean get() = preview.isUpdate
    val newHosts: List<String> get() = if (preview.isUpdate) preview.newHosts else emptyList()
    val contents: ModContents = ModContents(preview.code)

    /**
     * 默认勾上哪些：高风险的不替用户勾，更新时沿用原来的选择、新增的一律不勾。
     * 洛雪脚本只有联网和音源两项，缺一项就完全不能用，所以都勾上，由界面写明它能访问任意网址
     */
    private fun ticked(preview: ModInstallPreview): Set<ModPermission> {
        val requested = preview.manifest.requestedPermissions
        val installed = preview.installed
        return when {
            installed != null -> requested.filterTo(HashSet(), installed::isGranted) - preview.newPermissions.toSet()
            preview.manifest.kind == ModKind.Lx -> requested
            else -> requested.filterTo(HashSet()) { !preview.manifest.isRisky(it) && it !in unsupportedOnApple }
        }
    }
}

data class ModLogEntry(val id: Long, val timeMs: Long, val isError: Boolean, val message: String)

/** iOS 上用不了的权限，确认页和详情里直接写明，不让用户以为开了就有用。系统不让应用改音量 */
internal val unsupportedOnApple = setOf(ModPermission.Volume)

/** 能访问任意网址的联网权限按高风险提示，写明了主机的才算一般 */
internal fun ModManifest.isRisky(permission: ModPermission): Boolean =
    permission.risk == ModPermissionRisk.High || permission == ModPermission.Network && NetworkRule.ANY in networkHosts

private fun ModManifest.rights(granted: Set<ModPermission>, isNew: (ModPermission) -> Boolean): List<ModRight> = requestedPermissions.map {
    ModRight(it.id, isGranted = it in granted && it !in unsupportedOnApple, isRisky = isRisky(it), isNew = isNew(it), isUnsupported = it in unsupportedOnApple)
}.sortedByDescending { it.isRisky }

private fun ModManifest.info(rights: List<ModRight>, isOn: Boolean) = ModInfo(
    id, name, version, author, description, homepage, isScript = kind == ModKind.Lx, isScriptHost = id == BundledMods.LX_HOST,
    isBundled = false, isEdited = false, isOn = isOn, isRunning = isOn, haltReason = null, canCheckUpdate = updateUrl.isNotEmpty(),
    updateNotice = null, updateLink = null, look = look(), rights = rights, hosts = networkHosts, hasSettings = settings.isNotEmpty(), login = null,
    asksScriptsFirst = false, muted = emptyList(), pages = emptyList(), syncs = emptyList(), fileCount = 0, sizeBytes = 0L
)

internal fun InstalledMod.info(): ModInfo = manifest.info(
    rights = manifest.rights(manifest.requestedPermissions.filterTo(HashSet(), ::isGranted)) { false }, isOn = switchedOn
).copy(
    isBundled = bundled, isEdited = edited, isRunning = running, haltReason = if (halt == null) null else haltMessage,
    updateNotice = updateNotice?.log, updateLink = updateNotice?.url, hosts = manifest.networkHosts + serverHosts, login = login(),
    asksScriptsFirst = lxMode == LxMode.Always, muted = muted.mapNotNull { ModWish.find(manifest, it) }.map(::mutedWish),
    pages = ModBars.listedPages(this).map { ModPageEntry(ModPageLink(id, ModPageTarget(it.id)), it.title, it.description, it.icon?.shapes().orEmpty()) },
    syncs = syncChoices(), fileCount = files.size, sizeBytes = sizeBytes
)

private fun mutedWish(wish: ModWish) = when (wish) {
    is ModWish.Permission -> ModMuted(wish.key, wish.permission.id, "")
    is ModWish.Option -> ModMuted(wish.key, null, wish.setting.title)
}

private fun InstalledMod.login(): ModLogin? {
    val source = contributions.source ?: return null
    val login = source.login ?: return null
    return ModLogin(
        source.name, login.hint, login.fields.map { ModLoginInput(it.key, it.title, it.type, it.placeholder) },
        hasForm = login.form, hasCode = login.qr, webAddress = login.web?.url, doneCookies = login.web?.done.orEmpty(),
        accountName = accountName, isExpired = accountExpired
    )
}

internal fun initialOf(name: String): String = name.firstOrNull(Char::isLetterOrDigit)?.let { first ->
    val start = name.indexOf(first)
    if (first.isHighSurrogate() && start + 1 < name.length) name.substring(start, start + 2) else first.uppercase()
} ?: "♪"

internal fun hueOfId(id: String): Double = (abs(id.hashCode().toLong() * HUE_SPREAD) % 360L).toDouble()

internal fun ModManifest.look() = ModLook(
    initial = initialOf(name),
    hue = hueOf(color) ?: hueOfId(id),
    shapes = if (icon.isEmpty()) emptyList() else ModIcon.ofManifest(icon).layers.map(ModShape::of)
)

/** 没写颜色时由标识算出来，同一个标识永远是同一种颜色 */
private const val HUE_SPREAD = 2_654_435_761L

private fun hueOf(color: String): Double? {
    val value = color.removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16) ?: return null
    val (red, green, blue) = listOf(value shr 16, value shr 8 and 0xFF, value and 0xFF).map { it / 255.0 }
    val high = maxOf(red, green, blue)
    val span = high - minOf(red, green, blue)
    val sector = when {
        span == 0.0 -> 0.0
        high == red -> (green - blue) / span
        high == green -> (blue - red) / span + 2
        else -> (red - green) / span + 4
    }
    return (sector * 60 + 360) % 360
}
