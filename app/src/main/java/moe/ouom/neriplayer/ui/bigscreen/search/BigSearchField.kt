package moe.ouom.neriplayer.ui.bigscreen.search

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.search.ExploreSearchHistoryRepository
import moe.ouom.neriplayer.data.search.exploreSearchHistoryForDisplay
import moe.ouom.neriplayer.ui.bigscreen.component.BigButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigIconButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigLine
import moe.ouom.neriplayer.ui.bigscreen.component.BigMetrics
import moe.ouom.neriplayer.ui.bigscreen.component.BigNotice
import moe.ouom.neriplayer.ui.bigscreen.component.BigSectionTitle
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurface
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.component.BigTextInput
import moe.ouom.neriplayer.ui.component.focus.requestWhenLaidOut
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.util.platform.tryLaunch

private const val HistoryLimit = 12

/**
 * 搜索框
 *
 * 平时是一个普通按钮，按确定键才变成输入框并弹出键盘。
 * 一直是输入框的话，方向键会被它拿去移动光标，走不到下面的结果
 */
@Composable
internal fun BigSearchField(
    text: String,
    onChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onSpoken: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var editing by remember { mutableStateOf(false) }
    val button = remember { FocusRequester() }
    var returnFocus by remember { mutableStateOf(false) }
    LaunchedEffect(editing) {
        if (!editing && returnFocus) button.requestWhenLaidOut()
        returnFocus = editing
    }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (editing) {
            BigTextInput(
                text, onDone = {
                    editing = false
                    onSubmit()
                },
                modifier = Modifier.weight(1f), shape = CircleShape, height = SearchFieldHeight, icon = Icons.Rounded.Search,
                action = ImeAction.Search, onChange = onChange
            )
        } else {
            BigSurface(
                onClick = { editing = true },
                shape = CircleShape,
                modifier = Modifier.weight(1f).height(SearchFieldHeight).focusRequester(button),
                focusKey = "field",
                focusedScale = 1.02f,
                contentAlignment = Alignment.CenterStart
            ) {
                Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(24.dp))
                    BigLine(
                        text.ifEmpty { stringResource(AppR.string.tv_search_hint) }, BigText.title,
                        Modifier.padding(start = 12.dp), alpha = if (text.isEmpty()) 0.72f else 1f
                    )
                }
            }
        }
        BigVoiceButton(onSpoken)
    }
}

private val SearchFieldHeight = 50.dp

/** 遥控器带话筒的电视能说着搜；设备没有语音识别时不显示 */
@Composable
private fun BigVoiceButton(onSpoken: (String) -> Unit) {
    val listen = rememberBigVoice(onSpoken) ?: return
    BigIconButton(Icons.Rounded.Mic, stringResource(AppR.string.tv_search_voice), listen, focusKey = "voice")
}

/** 打开系统的语音识别，听到的话交给 [onSpoken]；设备没有语音识别时返回空 */
@Composable
internal fun rememberBigVoice(onSpoken: (String) -> Unit): (() -> Unit)? {
    val context = LocalContext.current
    val prompt = stringResource(AppR.string.tv_search_hint)
    val intent = remember(prompt) {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
    }
    val available = remember(context) { intent.resolveActivity(context.packageManager) != null }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        spokenWords(result.resultCode, result.data)?.let(onSpoken)
    }
    return if (available) ({ launcher.tryLaunch(intent) }) else null
}

/** 取消或出错时有的识别程序也带着字回来，只认它说识别成功的 */
internal fun spokenWords(resultCode: Int, data: Intent?): String? =
    data?.takeIf { resultCode == Activity.RESULT_OK }?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.takeIf { it.isNotBlank() }

internal class BigSearchHistoryState(val words: List<String>, val record: (String) -> Unit, val clear: () -> Unit)

/** 和手机界面共用同一份搜索记录，关掉记录时这里也不记 */
@Composable
internal fun rememberBigSearchHistory(): BigSearchHistoryState {
    val context = LocalContext.current
    val scope = rememberStorageSafeScope()
    val repo = remember(context) { ExploreSearchHistoryRepository(context) }
    val saved by repo.historyFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val enabled by AppContainer.settingsRepo.exploreSearchHistoryEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    return BigSearchHistoryState(
        words = remember(saved, enabled) { exploreSearchHistoryForDisplay(enabled, saved).take(HistoryLimit) },
        record = { words -> if (enabled) scope.launch { repo.record(words) } },
        clear = { scope.launch { repo.clear() } }
    )
}

@Composable
internal fun BigSearchHistory(words: List<String>, onPick: (String) -> Unit, onClear: () -> Unit) {
    if (words.isEmpty()) return BigNotice(title = stringResource(AppR.string.tv_search_empty), icon = Icons.Rounded.Search)
    Column(Modifier.fillMaxSize().padding(start = BigMetrics.edge, end = BigMetrics.edge, top = 20.dp)) {
        BigSectionTitle(stringResource(CoreCommonR.string.search_history))
        val first = remember { FocusRequester() }
        FlowRow(
            modifier = Modifier.padding(top = 12.dp).historyFocus(first),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            words.forEachIndexed { index, word ->
                val entry = if (index == 0) Modifier.focusRequester(first) else Modifier
                BigButton(word, onClick = { onPick(word) }, focusKey = "history/$word", modifier = entry.widthIn(max = 320.dp))
            }
            BigIconButton(Icons.Rounded.Delete, stringResource(AppR.string.tv_search_clear), onClear, size = 44.dp, focusKey = "history_clear")
        }
    }
}

/** 往下走进来先到第一个词，免得正好落在清空按钮上；走到最右边就停住，不跳回上面的话筒 */
internal fun Modifier.historyFocus(first: FocusRequester): Modifier = focusProperties {
    onEnter = { if (requestedFocusDirection == FocusDirection.Down) first.requestFocus() }
    onExit = { if (requestedFocusDirection == FocusDirection.Right) cancelFocusChange() }
}.focusGroup()
