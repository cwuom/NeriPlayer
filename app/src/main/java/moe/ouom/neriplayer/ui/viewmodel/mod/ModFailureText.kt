package moe.ouom.neriplayer.ui.viewmodel.mod

import android.content.res.Resources
import androidx.annotation.StringRes
import java.io.IOException
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.ModPlatformNames
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.runtime.ModCallException
import moe.ouom.neriplayer.mod.runtime.ModStoppedException
import moe.ouom.neriplayer.mod.runtime.ModTimeoutException
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.screen.mod.modPermissionText
import moe.ouom.neriplayer.ui.viewmodel.feedbackText

/** 应用自己知道原因的失败换成用户看得懂的话，其他错误原样给出模组的说明 */
internal fun modFailureText(error: IOException, @StringRes fallback: Int): UiText =
    knownModFailure(error) ?: feedbackText(fallback, error.message.orEmpty())

/** 点了菜单或按钮却没做成时说的话。用户自己没同意的不用再说一遍，返回 null。[fallback] 在不知道原因时用，里面填模组的名字 */
internal fun modActionFailure(
    error: IOException, modName: String, resources: Resources, @StringRes fallback: Int = CoreCommonR.string.mod_menu_failed
): String? {
    val call = error as? ModCallException
    if (call?.code == ModCallException.DECLINED) return null
    // 登录过期的原因是模组写给用户看的，别的说明写给开发者看
    val reason = knownModFailure(error)?.resolve(resources) ?: call?.message?.takeIf { call.code == ModCallException.EXPIRED }
    return if (reason != null) "$modName: $reason" else resources.getString(fallback, modName)
}

private fun knownModFailure(error: IOException): UiText? = when (error) {
    is ModDeniedException -> missingPermission(error.permission)
    is ModStoppedException -> feedbackText(CoreCommonR.string.mod_failure_stopped)
    is ModTimeoutException -> feedbackText(CoreCommonR.string.mod_failure_timeout)
    is ModCallException -> error.missing?.let(::missingPermission) ?: signedOut(error.signedOut) ?: signIn(error)
    else -> null
}

private fun missingPermission(permission: ModPermission): UiText =
    feedbackText(CoreCommonR.string.mod_missing_permission, feedbackText(modPermissionText(permission).title))

private fun signedOut(platform: String?): UiText? =
    ModPlatformNames[platform]?.let { feedbackText(CoreCommonR.string.mod_failure_signed_out, feedbackText(it)) }

/** 模组写明了原因的过期照它写的显示 */
private fun signIn(error: ModCallException): UiText? = when {
    error.code == ModCallException.RENEWED -> feedbackText(CoreCommonR.string.mod_failure_renewed)
    error.code == ModCallException.EXPIRED && error.message == ModCallException.EXPIRED_MESSAGE ->
        feedbackText(CoreCommonR.string.mod_failure_expired)
    else -> null
}
