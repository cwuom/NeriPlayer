package moe.ouom.neriplayer.ui.region

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.DeviceRegion
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.settings.home.ContentRegion

/** 是否按海外用户排列平台；设置还没读出来时先用本机判断，免得先按国内排一遍再跳 */
@Composable
internal fun rememberIsInternational(): Boolean {
    val international by AppContainer.settingsRepo.internationalizationEnabledFlow
        .collectAsStateWithLifecycle(initialValue = detectedInternational())
    return international
}

private fun detectedInternational(): Boolean = DeviceRegion.mainlandChina.value == false

internal fun contentRegionLabel(international: Boolean): Int =
    if (international) CoreCommonR.string.content_region_international
    else CoreCommonR.string.content_region_mainland_china

internal fun contentRegionOf(international: Boolean): ContentRegion =
    if (international) ContentRegion.INTERNATIONAL else ContentRegion.MAINLAND_CHINA
