package moe.ouom.neriplayer.mod.store

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.NetworkRule

@Serializable
enum class ModHalt {
    /** 反复超时或占满内存，由应用停用，用户重新打开开关即可再试 */
    @SerialName("faulty")
    Faulty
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
    val halt: ModHalt? = null,
    val haltMessage: String = "",
    val installedAt: Long = 0L,
    val updateNotice: ModUpdateNotice? = null,
    val accountName: String? = null,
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
    /** 洛雪脚本归自带的“洛雪音源”管，那边关掉或收回权限，这里同样失效 */
    @Transient val group: ModGroup? = null
) {
    val id: String get() = manifest.id
    val running: Boolean get() = switchedOn && group?.running != false

    /** 用户自己拨的那个开关。它所属的总开关关着时，这里仍然是打开的 */
    val switchedOn: Boolean get() = enabled && halt == null

    fun isGranted(permission: ModPermission): Boolean =
        permission.id in grants && permission.id in manifest.permissions && group?.grants?.contains(permission.id) != false

    /** 用户在登录表单里亲手填写的服务器也算白名单，但仍然要有联网权限 */
    fun allowedHosts(): List<NetworkRule> =
        if (!isGranted(ModPermission.Network)) emptyList()
        else (manifest.networkHosts + serverHosts).mapNotNull(NetworkRule::parse)
}

data class ModGroup(val running: Boolean, val grants: Set<String>)

@Serializable
data class ModUpdateNotice(val log: String, val url: String? = null)
