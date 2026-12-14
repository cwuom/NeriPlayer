package moe.ouom.neriplayer.ui.screen.tab.explore

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource

internal val ExploreLinkPlaceholderMaxWidth = 480.dp
internal const val EXPLORE_LINK_PLACEHOLDER_TAG = "explore_link_placeholder"

/**
 * 来源要等翻页落定才更新, 头部里随来源出现的行会在标签动画之后才挤动下方结果区;
 * 所以头部只留网易云未登录警告, 链接识别说明放进链接识别页, 跟着页面一起滑入。
 * 设置读出前来源只是临时默认值, 国际版随后会切到 YouTube Music, 不能先展开一条错误警告再收起
 */
internal fun shouldShowExploreHeaderSourceNotice(
    selectedSearchSource: SearchSource,
    isNeteaseLoggedIn: Boolean,
    sourceSettled: Boolean
): Boolean = sourceSettled && selectedSearchSource == SearchSource.NETEASE && !isNeteaseLoggedIn

@Composable
internal fun ExploreHeaderSourceNotice(
    selectedSearchSource: SearchSource,
    isNeteaseLoggedIn: Boolean,
    sourceSettled: Boolean
) {
    AnimatedVisibility(
        visible = shouldShowExploreHeaderSourceNotice(selectedSearchSource, isNeteaseLoggedIn, sourceSettled),
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut()
    ) {
        ExploreInlineNotice(
            text = stringResource(CoreCommonR.string.netease_login_required_search),
            warning = true
        )
    }
}

@Composable
internal fun ExploreLinkRecognitionPlaceholder(
    horizontalPadding: Dp,
    bottomPadding: Dp,
    modifier: Modifier = Modifier
) {
    // 和搜索中的占位一样避开迷你播放器, 横屏矮窗口里说明卡片才不会被盖住
    Box(
        modifier
            .fillMaxSize()
            .padding(bottom = bottomPadding),
        Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .testTag(EXPLORE_LINK_PLACEHOLDER_TAG)
                .widthIn(max = ExploreLinkPlaceholderMaxWidth)
                .fillMaxWidth()
                .padding(horizontal = horizontalPadding),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = stringResource(CoreCommonR.string.explore_link_recognition_placeholder),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center
            )
            ExploreInlineNotice(
                text = stringResource(CoreCommonR.string.explore_link_input_hint),
                warning = false
            )
        }
    }
}

@Composable
private fun ExploreInlineNotice(text: String, warning: Boolean) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (warning) colors.errorContainer.copy(alpha = 0.6f)
                else colors.surfaceContainerHigh
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (warning) Icons.Outlined.ErrorOutline else Icons.Outlined.Info,
            contentDescription = null,
            tint = if (warning) colors.onErrorContainer else colors.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = if (warning) colors.onErrorContainer else colors.onSurfaceVariant
        )
    }
}
