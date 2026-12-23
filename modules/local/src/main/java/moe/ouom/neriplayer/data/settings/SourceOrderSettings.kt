package moe.ouom.neriplayer.data.settings

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository

/** 用户在探索页拖出来的顺序，空列表表示跟随默认顺序 */
class SourceOrderSettings internal constructor(private val stored: AutoSettingsRepository) {
    val exploreSourceOrderFlow: Flow<List<String>> =
        stored.exploreSourceOrderFlow.map(::parseTabOrder).distinctUntilChanged()

    /** 模组音源之间的顺序，存的是模组编号 */
    val modSourceOrderFlow: Flow<List<String>> =
        stored.modSourceOrderFlow.map(::parseTabOrder).distinctUntilChanged()

    suspend fun setExploreSourceOrder(order: List<String>) = stored.setExploreSourceOrder(order.joinToString(","))

    suspend fun setModSourceOrder(order: List<String>) = stored.setModSourceOrder(order.joinToString(","))
}

internal fun parseTabOrder(raw: String): List<String> =
    raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
