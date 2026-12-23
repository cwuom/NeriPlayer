package moe.ouom.neriplayer.core.mod

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.mod.broker.ModDialog
import moe.ouom.neriplayer.mod.broker.ModScreen
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.feedback.startActivityOrShowUnavailable

/** 等用户回答的一个弹窗，没有回答就是关掉了 */
internal class ModAsk(val modName: String, val dialog: ModDialog) {
    private val answer = CompletableDeferred<JsonElement?>()

    fun reply(value: JsonElement?) {
        answer.complete(value)
    }

    suspend fun await(): JsonElement? = answer.await()
}

/** 模组要显示给用户的内容。同一时间只有一个弹窗，后来的排队 */
internal class AppModScreen(private val context: Context) : ModScreen {
    private val turn = Mutex()
    private val shown = MutableStateFlow<ModAsk?>(null)
    val ask: StateFlow<ModAsk?> = shown.asStateFlow()

    /** 带上模组名，用户才知道这句话不是应用说的 */
    override fun toast(modName: String, message: String) = AppFeedback.show(message = "$modName: $message")

    override suspend fun ask(modName: String, dialog: ModDialog): JsonElement? = turn.withLock {
        val request = ModAsk(modName, dialog)
        shown.value = request
        try {
            request.await()
        } finally {
            // 模组中途被停用时，还没回答的弹窗也一起收走
            shown.value = null
        }
    }

    override suspend fun copy(modName: String, text: String) = withContext(Dispatchers.Main) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(modName, text))
        toast(modName, string(CoreCommonR.string.mod_copied))
    }

    override suspend fun open(modName: String, url: String): Boolean {
        val question = ModDialog(string(CoreCommonR.string.mod_open_page), url, confirm = string(CoreCommonR.string.mod_open_page_confirm))
        if (ask(modName, question) == null) return false
        start(Intent(Intent.ACTION_VIEW, url.toUri()))
        return true
    }

    override suspend fun share(text: String) = start(
        Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)
    )

    private suspend fun start(intent: Intent) {
        withContext(Dispatchers.Main) { context.startActivityOrShowUnavailable(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private fun string(id: Int): String = LanguageManager.applyLanguage(context).getString(id)
}
