package moe.ouom.neriplayer.ui.region

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.onEach
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.DeviceRegion
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.settings.home.ContentRegion

/** 上次读到的设置，再次进入页面时先用它。用户选的地区可能和本机判断的不一样 */
@Volatile
private var lastInternational: Boolean? = null

/** 是否按海外用户排列平台；设置还没读出来时先用上次的或本机判断，免得先按国内排一遍再跳 */
@Composable
internal fun rememberIsInternational(): Boolean = rememberInternationalSetting() ?: expectedInternational()

/** 用户的设置，null 表示还没读出来 */
@Composable
internal fun rememberInternationalSetting(): Boolean? {
    val settings = AppContainer.settingsRepo
    val international by remember(settings) { settings.internationalizationEnabledFlow.onEach { lastInternational = it } }
        .collectAsStateWithLifecycle(initialValue = null)
    return international
}

internal fun expectedInternational(): Boolean = lastInternational ?: (DeviceRegion.mainlandChina.value == false)

internal fun contentRegionLabel(international: Boolean): Int =
    if (international) CoreCommonR.string.content_region_international
    else CoreCommonR.string.content_region_mainland_china

internal fun contentRegionOf(international: Boolean): ContentRegion =
    if (international) ContentRegion.INTERNATIONAL else ContentRegion.MAINLAND_CHINA
