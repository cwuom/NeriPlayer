package moe.ouom.neriplayer.ui.viewmodel.tab

import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseRiskControlException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseThrottledException
import moe.ouom.neriplayer.ui.viewmodel.feedbackText

/** 网易云搜索失败的原因：业务码给出可操作的提示，其余沿用异常信息 */
internal fun neteaseSearchFailureReason(error: Exception): Any = when (error) {
    is NeteaseRiskControlException -> feedbackText(CoreCommonR.string.error_netease_risk_control, error.code)
    is NeteaseThrottledException -> feedbackText(CoreCommonR.string.error_netease_throttled, error.code)
    is NeteaseApiException -> feedbackText(CoreCommonR.string.error_netease_api_code, error.code)
    else -> error.message ?: feedbackText(CoreCommonR.string.github_sync_failed_message)
}
