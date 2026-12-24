package moe.ouom.neriplayer.mod

import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 安装前给用户看的内容。确认安装时用的就是这份 [code]，不会重新下载 */
class ModInstallPreview(
    val manifest: ModManifest,
    val code: ModPackage,
    val installed: InstalledMod?
) {
    val script: String get() = code.script
    val sha256: String get() = code.sha256
    val isUpdate: Boolean get() = installed != null
    val isUnchanged: Boolean get() = installed?.sha256 == sha256

    /** 改自己的模组时，只要没有要新的权限和主机，就不必再走一遍确认 */
    val needsConsent: Boolean get() = !isUpdate || newPermissions.isNotEmpty() || newHosts.isNotEmpty()

    /** 更新时只有这些需要用户重新确认，已经同意过的沿用原来的选择 */
    val newPermissions: Set<ModPermission>
        get() = manifest.requestedPermissions - installed?.manifest?.requestedPermissions.orEmpty()

    /** 更新后新增的联网范围同样要让用户看到 */
    val newHosts: List<String>
        get() = manifest.networkHosts - installed?.manifest?.networkHosts.orEmpty().toSet()
}
