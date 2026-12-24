package moe.ouom.neriplayer.core.player.lyrics.script

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.lyrics.align.reloadExternalLyrics
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.lyrics.script.ChineseScript
import moe.ouom.neriplayer.lyrics.script.ChineseScriptConverter

/** 只在显示时转换：保存、局域网共享和逐字对齐都要用原文 */
object ReaderLyricScript {
    private val off = MutableStateFlow<ChineseScriptConverter?>(null)
    private val chosen by lazy(LazyThreadSafetyMode.SYNCHRONIZED, ::create)

    val converter: StateFlow<ChineseScriptConverter?>
        get() = if (PlayerDependencies.isInitialized()) chosen else off

    internal fun convert(lyrics: List<LyricEntry>): List<LyricEntry> = converter.value?.convert(lyrics) ?: lyrics

    private fun create(): StateFlow<ChineseScriptConverter?> {
        val context = PlayerDependencies.applicationContext
        val enabled = PlayerDependencies.repositories.settingsRepo
            .settingFlow(AutoSettingsSchema.display.lyricChineseConversionEnabled)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val converters = readerConverters(enabled, languageChanges(context)) { ChineseScript.forReader(context) }
            .flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.Eagerly, null)
        scope.launch { converters.dropWhile { it == null }.collect { reloadExternalLyrics() } }
        return converters
    }
}

internal fun readerConverters(
    enabled: Flow<Boolean>,
    languageChanges: Flow<Unit>,
    script: () -> ChineseScript?
): Flow<ChineseScriptConverter?> =
    combine(enabled, languageChanges) { on, _ -> if (on) script() else null }
        .distinctUntilChanged()
        .map { it?.converter }

// LanguageManager.changes 不管系统语言，系统语言变化时进程也不重启，只有配置回调能知道
private fun languageChanges(context: Context): Flow<Unit> {
    val configurationChanges = callbackFlow {
        val callbacks = object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                trySend(Unit)
            }

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = Unit
        }
        context.registerComponentCallbacks(callbacks)
        send(Unit)
        awaitClose { context.unregisterComponentCallbacks(callbacks) }
    }
    return combine(LanguageManager.changes, configurationChanges) { _, _ -> }
}
