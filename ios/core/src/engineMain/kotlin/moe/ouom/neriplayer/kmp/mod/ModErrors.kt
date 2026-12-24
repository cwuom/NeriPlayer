package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.data.model.extension.ModNetworkException
import moe.ouom.neriplayer.data.model.extension.ModSongRefusedException
import moe.ouom.neriplayer.data.model.extension.ModUnavailableException
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ManifestProblem
import moe.ouom.neriplayer.mod.runtime.ModCallException
import moe.ouom.neriplayer.mod.runtime.ModStoppedException
import moe.ouom.neriplayer.mod.runtime.ModTimeoutException

internal class InsecureAddressException : IOException("only https addresses are accepted")

/** 用户在登录表单里填的服务器地址写错了 */
internal class BadServerException : IOException("the server address is not valid")

/** 用户自己没同意的，不用再说一遍 */
internal val Throwable.isDeclined: Boolean get() = (this as? ModCallException)?.code == ModCallException.DECLINED

internal fun troubleOf(error: Throwable): ModTrouble = when (error) {
    is ModDeniedException -> ModTrouble(ModTroubleKind.MISSING_PERMISSION, error.permission.id)
    is ModStoppedException -> ModTrouble(ModTroubleKind.STOPPED)
    is ModTimeoutException -> ModTrouble(ModTroubleKind.TIMEOUT)
    is ModUnavailableException -> ModTrouble(ModTroubleKind.MISSING_MOD)
    is ModSongRefusedException -> refusal(error)
    is InsecureAddressException -> ModTrouble(ModTroubleKind.INSECURE_ADDRESS)
    is BadServerException -> ModTrouble(ModTroubleKind.BAD_SERVER)
    is ModCallException -> callTrouble(error)
    is ManifestException -> ModTrouble(manifestTrouble(error.problem), error.detail)
    else -> ModTrouble(ModTroubleKind.OTHER, error.message.orEmpty())
}

/** 模组写了原因就照原文说。没写时，应用只认得要登录这一种 */
private fun refusal(error: ModSongRefusedException): ModTrouble = when {
    error.userMessage != null -> ModTrouble(ModTroubleKind.REASON, error.userMessage.orEmpty())
    error.action?.login == true -> ModTrouble(ModTroubleKind.EXPIRED)
    else -> ModTrouble(ModTroubleKind.UNPLAYABLE, error.reason)
}

private fun callTrouble(error: ModCallException): ModTrouble {
    val message = error.message.orEmpty()
    error.missing?.let { return ModTrouble(ModTroubleKind.MISSING_PERMISSION, it.id) }
    error.signedOut?.let { return ModTrouble(ModTroubleKind.SIGNED_OUT, it) }
    return when (error.code) {
        ModCallException.RENEWED -> ModTrouble(ModTroubleKind.RENEWED)
        ModCallException.EXPIRED -> if (message == ModCallException.EXPIRED_MESSAGE) ModTrouble(ModTroubleKind.EXPIRED) else ModTrouble(ModTroubleKind.REASON, message)
        else -> ModTrouble(ModTroubleKind.OTHER, message)
    }
}

private fun manifestTrouble(problem: ManifestProblem): ModTroubleKind = when (problem) {
    ManifestProblem.MissingHeader -> ModTroubleKind.NO_HEADER
    ManifestProblem.MissingName -> ModTroubleKind.NO_NAME
    ManifestProblem.InvalidId -> ModTroubleKind.BAD_ID
    ManifestProblem.UnsupportedApi -> ModTroubleKind.UNSUPPORTED_API
    ManifestProblem.UnknownPermission -> ModTroubleKind.UNKNOWN_PERMISSION
    ManifestProblem.InvalidHost -> ModTroubleKind.BAD_HOST
    ManifestProblem.InvalidSetting -> ModTroubleKind.BAD_SETTING
    ManifestProblem.InvalidUpdateUrl -> ModTroubleKind.BAD_UPDATE_URL
    ManifestProblem.TooLarge -> ModTroubleKind.TOO_LARGE
    ManifestProblem.InvalidArchive -> ModTroubleKind.BAD_ARCHIVE
    ManifestProblem.PackageTooLarge -> ModTroubleKind.PACKAGE_TOO_LARGE
    ManifestProblem.MissingEntry -> ModTroubleKind.NO_ENTRY
    ManifestProblem.InvalidPath -> ModTroubleKind.BAD_PATH
    ManifestProblem.InvalidWords -> ModTroubleKind.BAD_WORDS
}

/** 交给 Swift 的模组操作都经过这里 */
internal suspend inline fun <T> modGuarded(crossinline block: suspend () -> T): T = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (known: NeriException) {
    throw known
} catch (error: Throwable) {
    throw error.toModException()
}

/** 连不上服务器和没有网一样，过一会儿可能就好了，播放器会再试 */
internal fun Throwable.toModException(): NeriException =
    if (this is ModNetworkException) NeriException(ErrorKind.OFFLINE, message.orEmpty(), this)
    else NeriException(ErrorKind.MOD, message ?: toString(), this, troubleOf(this))
