package moe.ouom.neriplayer.ui.component.status

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.platform.youtube.api.auth.hasLoginCookies
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicNoticeException

/** 服务端明确不给未登录的用户内容时，重试没有意义，先建议登录 */
internal fun youTubeSignInHelps(error: Throwable, auth: YouTubeAuthBundle): Boolean =
    error is YouTubeMusicNoticeException && !auth.hasLoginCookies()

@Composable
internal fun YouTubeFeedFailurePanel(
    reason: String,
    signInHelps: Boolean,
    onSignIn: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    val retry = PanelAction(stringResource(R.string.home_feed_retry), onRetry)
    val signIn = PanelAction(stringResource(R.string.youtube_sign_in), onSignIn).takeIf { signInHelps }
    ContentStatePanel(
        icon = Icons.Outlined.CloudOff,
        title = stringResource(R.string.home_feed_failed_title),
        modifier = modifier,
        message = reason,
        primary = signIn ?: retry,
        secondary = retry.takeIf { signIn != null }
    )
}
