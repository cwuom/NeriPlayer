package moe.ouom.neriplayer.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.data.model.settings.home.hiddenModHomeAfter
import moe.ouom.neriplayer.data.model.settings.home.parseHiddenModHome
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository

/** 用户在探索页拖出来的顺序，空列表表示跟随默认顺序 */
class SourceOrderSettings internal constructor(private val stored: AutoSettingsRepository, private val store: DataStore<Preferences>) {
    val exploreSourceOrderFlow: Flow<List<String>> =
        stored.exploreSourceOrderFlow.map(::parseTabOrder).distinctUntilChanged()

    /** 模组音源之间的顺序，存的是模组编号 */
    val modSourceOrderFlow: Flow<List<String>> =
        stored.modSourceOrderFlow.map(::parseTabOrder).distinctUntilChanged()

    /** 用户从首页藏起来的模组分区，大陆和海外的首页共用。顺序和内置分区存在一起 */
    val hiddenModHomeFlow: Flow<Set<String>> = stored.modHomeHiddenFlow.map(::parseHiddenModHome).distinctUntilChanged()

    suspend fun setModHomeVisible(key: String, visible: Boolean) {
        store.edit { it[AutoSettingsKeys.MOD_HOME_HIDDEN] = hiddenModHomeAfter(it[AutoSettingsKeys.MOD_HOME_HIDDEN], key, visible) }
    }

    suspend fun setExploreSourceOrder(order: List<String>) = stored.setExploreSourceOrder(order.joinToString(","))

    suspend fun setModSourceOrder(order: List<String>) = stored.setModSourceOrder(order.joinToString(","))
}

internal fun parseTabOrder(raw: String): List<String> =
    raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
