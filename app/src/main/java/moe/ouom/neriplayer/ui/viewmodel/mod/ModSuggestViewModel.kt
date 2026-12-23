package moe.ouom.neriplayer.ui.viewmodel.mod

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.audio.ModCatalog

/** [query] 为空时 [words] 是大家在搜的词，否则是猜用户想搜的词 */
internal data class ModSuggestions(val modId: String = "", val query: String = "", val words: List<String> = emptyList())

/** 搜索框下面的联想词。取不到就不显示，不打扰正在打字的人 */
internal class ModSuggestViewModel(private val catalog: ModCatalog = AppContainer.mods.catalog) : ViewModel() {
    private val mutableState = MutableStateFlow(ModSuggestions())
    val state = mutableState.asStateFlow()
    private val hot = HashMap<String, ModSuggestions>()
    private var job: Job? = null

    /** [modId] 为空说明现在不需要。新的词到之前留着旧的，一边打字一边闪会看不清 */
    fun show(modId: String?, text: String) {
        val query = text.trim()
        job?.cancel()
        if (modId != state.value.modId) mutableState.value = ModSuggestions(modId.orEmpty())
        if (modId == null) return
        val known = hot[modId]
        if (query.isEmpty() && known != null) {
            mutableState.value = known
            return
        }
        job = viewModelScope.launch {
            if (query.isNotEmpty()) delay(TYPING_PAUSE)
            val found = ModSuggestions(modId, query, ask(modId, query))
            if (query.isEmpty() && found.words.isNotEmpty()) hot[modId] = found
            mutableState.value = found
        }
    }

    private suspend fun ask(modId: String, query: String): List<String> = try {
        catalog.suggest(modId, query)
    } catch (error: IOException) {
        NPLogger.w("ModSuggest", "suggestions of $modId failed", error)
        emptyList()
    }

    private companion object {
        val TYPING_PAUSE = 250.milliseconds
    }
}
