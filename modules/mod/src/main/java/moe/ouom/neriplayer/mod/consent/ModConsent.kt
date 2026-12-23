package moe.ouom.neriplayer.mod.consent

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.manifest.ModSettingType
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 模组想打开的一项。[key] 用来记问过几次 */
sealed interface ModWish {
    val key: String

    data class Permission(val permission: ModPermission) : ModWish {
        override val key: String get() = permission.id
    }

    /** 模组自己的一个开关，名称和说明都是模组写的 */
    data class Option(val setting: ModSetting) : ModWish {
        override val key: String get() = optionKey(setting.key)
    }

    companion object {
        /** 权限的名字里没有冒号，两类不会撞在一起 */
        private const val OPTION = "setting:"

        internal fun optionKey(setting: String): String = OPTION + setting

        /** 清单里没有这一项时为空，更新以后去掉的也算 */
        fun find(manifest: ModManifest, key: String): ModWish? =
            if (key.startsWith(OPTION)) manifest.settings.firstOrNull { it.type == ModSettingType.Switch && optionKey(it.key) == key }?.let(::Option)
            else manifest.requestedPermissions.firstOrNull { it.id == key }?.let(::Permission)
    }
}

/**
 * 要问用户的一句话。怎么显示由应用决定，模组只能附上 [reason]，它必须和应用自己的说明分开
 *
 * [canMute] 为真时才给出“不再提示”
 */
class ModConsent(val mod: InstalledMod, val wish: ModWish, val reason: String, val canMute: Boolean)

enum class ModConsentAnswer {
    Allow,

    /** 关掉和一直没有回答也算 */
    Deny,

    /** 拒绝，并且不再提示 */
    Never
}

/**
 * 正等着模组做完一件事的人，跟着那次调用发出的请求走
 *
 * 钩子、事件、定时任务、取播放地址和 AI 工具的试运行都没有它，所以它们缺权限时直接被拒绝，不会弹出询问
 */
class ModCaller internal constructor(
    /** 用户刚点了这个模组的菜单或按钮。不是的话，同一项从打开应用到关掉只问一次 */
    internal val tapped: Boolean
) : AbstractCoroutineContextElement(ModCaller) {
    /** 这一次已经被拒绝过，不能换一项接着问 */
    @Volatile
    internal var refused = false

    /** 等不及已经走了。问题还开着时用户仍然可以答应，权限照样打开，只是那件事不再做 */
    @Volatile
    internal var left = false

    /** 拒绝过或者已经走了，都不再弹出新的问题。排着队的也算 */
    internal val finished: Boolean get() = refused || left

    internal companion object Key : CoroutineContext.Key<ModCaller>
}
