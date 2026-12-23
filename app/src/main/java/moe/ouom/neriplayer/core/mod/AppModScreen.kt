package moe.ouom.neriplayer.core.mod

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.extension.ModAction
import moe.ouom.neriplayer.mod.broker.AppPage
import moe.ouom.neriplayer.mod.broker.ModRemoval
import moe.ouom.neriplayer.mod.broker.ModScreen
import moe.ouom.neriplayer.mod.broker.ModSnackbar
import moe.ouom.neriplayer.mod.broker.ModSnackbarEnd
import moe.ouom.neriplayer.mod.consent.ModConsent
import moe.ouom.neriplayer.mod.consent.ModConsentAnswer
import moe.ouom.neriplayer.mod.dialog.ModDialog
import moe.ouom.neriplayer.mod.dialog.ModProgress
import moe.ouom.neriplayer.mod.hook.ModRefusal
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.page.ModHomeSection
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.feedback.startActivityOrShowUnavailable

/** 等用户回答的一个弹窗，没有回答就是关掉了。[lines] 接在说明后面一行一条，可以有上千条 */
internal class ModAsk(val modName: String, val dialog: ModDialog, val lines: List<String> = emptyList()) {
    private val answer = CompletableDeferred<JsonElement?>()

    /** 界面放在这里的草稿。转屏时界面会整个重建，填到一半的内容不能跟着没了 */
    var draft: Any? = null

    /** 弹窗里的内容块由一页临时的页面管着，弹窗没了才能关掉它 */
    var onGone: () -> Unit = {}

    fun reply(value: JsonElement?) {
        answer.complete(value)
    }

    suspend fun await(): JsonElement? = answer.await()
}

/** 等用户决定要不要打开一项权限或选项。只有界面上的按钮能回答它 */
internal class ModConsentAsk(val question: ModConsent) {
    private val answer = CompletableDeferred<ModConsentAnswer>()

    fun reply(value: ModConsentAnswer) {
        answer.complete(value)
    }

    suspend fun await(): ModConsentAnswer = answer.await()
}

/** 播放时的一句提示，旁边有模组给的按钮 */
internal class ModHint(val message: String, val action: ModAction)

/** 模组正在做的一件事，在屏幕上放到用户取消或者模组做完 */
internal class ModWorking(val modName: String, val progress: ModProgress) {
    private val cancelled = CompletableDeferred<Unit>()

    fun cancel() {
        cancelled.complete(Unit)
    }

    suspend fun awaitCancel() = cancelled.await()
}

/** 模组要显示给用户的内容。同一时间只有一个弹窗，后来的排队 */
internal class AppModScreen(private val context: Context) : ModScreen {
    private val refusals = ConcurrentHashMap<ModHook, Long>()
    private val turn = Mutex()
    private val pageOpeners = CopyOnWriteArrayList<(ModPageLink) -> Unit>()
    private val shown = MutableStateFlow<ModAsk?>(null)
    val ask: StateFlow<ModAsk?> = shown.asStateFlow()
    private val deciding = MutableStateFlow<ModConsentAsk?>(null)
    val consent: StateFlow<ModConsentAsk?> = deciding.asStateFlow()

    val hint = MutableStateFlow<ModHint?>(null)

    /** 登录窗口开着的是哪个模组 */
    val signingIn = MutableStateFlow<String?>(null)

    /** 每个模组最多一个，界面上只画最后开的那个，盖着它的弹窗关掉以后又看得到 */
    private val works = MutableStateFlow<List<ModWorking>>(emptyList())
    val working: StateFlow<List<ModWorking>> = works.asStateFlow()
    override val visible: Boolean get() = AppFeedback.isAppVisible
    val snackbars = AppModSnackbars({ visible }) { millis, action -> patience(millis, action) }

    override suspend fun snackbar(modName: String, snackbar: ModSnackbar): ModSnackbarEnd = snackbars.show(modName, snackbar)

    /** 开着读屏或者开关控制的人要更多时间，系统设置里写了多久就等多久 */
    private fun patience(millis: Long, action: Boolean): Long {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return millis
        val controls = if (action) AccessibilityManager.FLAG_CONTENT_CONTROLS else 0
        return context.getSystemService(AccessibilityManager::class.java)
            ?.getRecommendedTimeoutMillis(millis.toInt(), AccessibilityManager.FLAG_CONTENT_TEXT or controls)?.toLong() ?: millis
    }

    /** 在后台读设置，问的时候才读 */
    override suspend fun homeSections(): List<ModHomeSection> = AppModHome(AppContainer.settingsRepo).sections(::string)

    /** 等太久说明人已经走开，算没有同意，不让弹窗一直挡着 */
    override suspend fun consent(question: ModConsent): ModConsentAnswer = turn.withLock {
        val request = ModConsentAsk(question)
        deciding.value = request
        try {
            withTimeoutOrNull(CONSENT_WAIT_MILLIS) { request.await() } ?: ModConsentAnswer.Deny
        } finally {
            deciding.value = null
        }
    }

    /** 模组要打开的页面。对应的界面打开以后把它清掉，见 `OpenWantedPage` */
    val wantedPage = MutableStateFlow<AppPage?>(null)

    /** 播放页要有歌才能打开 */
    override fun show(page: AppPage) {
        if (PlayerManager.currentSongFlow.value != null) wantedPage.value = page
    }

    /** 带上模组名，用户才知道这句话不是应用说的。浮在最上层，底部的提示条会被全屏播放页和弹窗盖住 */
    override fun toast(modName: String, message: String) = AppFeedback.showToast(message = "$modName: $message")

    /** 一次下载很多首时可能连着拦下好几首，说一次就够了。后台自动切歌时不弹到别的应用上 */
    fun refused(refusal: ModRefusal, now: Long = SystemClock.elapsedRealtime()) {
        if (!AppFeedback.isAppVisible || !mayMention(refusal.hook, now)) return
        val text = if (refusal.hook == ModHook.BeforeDownload) CoreCommonR.string.mod_refused_download else CoreCommonR.string.mod_refused_play
        AppFeedback.showToast(message = LanguageManager.applyLanguage(context).getString(text, refusal.modName, refusal.title))
    }

    /** 只有真的说了才重新计时，不然一直有歌被拦下时就再也不说了 */
    internal fun mayMention(hook: ModHook, now: Long): Boolean {
        var quiet = false
        refusals.compute(hook) { _, last ->
            quiet = last != null && now - last < REFUSAL_QUIET_MILLIS
            if (quiet) last else now
        }
        return !quiet
    }

    override suspend fun ask(modName: String, dialog: ModDialog): JsonElement? = ask(ModAsk(modName, dialog))

    private suspend fun ask(request: ModAsk): JsonElement? = turn.withLock {
        shown.value = request
        try {
            request.await()
        } finally {
            // 模组中途被停用时，还没回答的弹窗也一起收走
            shown.value = null
            withContext(NonCancellable + Dispatchers.Main.immediate) { request.onGone() }
        }
    }

    override suspend fun progress(modName: String, progress: ModProgress) {
        val work = ModWorking(modName, progress)
        works.update { it + work }
        try {
            work.awaitCancel()
        } finally {
            works.update { it - work }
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

    /** 用户点了模组给的按钮。网页和模组平时自己打开的一样，先给用户看地址 */
    suspend fun follow(action: ModAction, modName: String) {
        val url = action.url
        when {
            action.login -> signingIn.value = action.modId
            url != null -> open(modName, url)
            else -> openPage(action.modId, ModPageTarget(action.page.orEmpty(), paramsOf(action.params)))
        }
    }

    /** 盖在最上面的那一层来打开页面：平时是应用的导航，试看页面时是编辑器自己 */
    fun onOpenPage(open: (ModPageLink) -> Unit): AutoCloseable {
        pageOpeners += open
        return AutoCloseable { pageOpeners -= open }
    }

    /** 界面不在时没有谁来打开，这次就算了 */
    override fun openPage(modId: String, target: ModPageTarget) {
        val link = ModPageLink(modId, target)
        ContextCompat.getMainExecutor(context).execute { pageOpeners.lastOrNull()?.invoke(link) }
    }

    override suspend fun share(text: String) = start(
        Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)
    )

    override suspend fun confirmRemoval(modName: String, removal: ModRemoval): Boolean {
        val strings = LanguageManager.applyLanguage(context)
        val count = removal.songs.size
        val title = when {
            removal.playlist != null -> strings.getString(CoreCommonR.string.mod_removal_playlist, removal.playlist, count)
            count == 1 -> strings.getString(CoreCommonR.string.mod_removal_liked)
            else -> strings.getString(CoreCommonR.string.mod_removal_liked_songs, count)
        }
        val note = strings.getString(CoreCommonR.string.mod_removal_note, removal.platform)
        val dialog = ModDialog(title, note, confirm = strings.getString(CoreCommonR.string.mod_removal_confirm))
        return ask(ModAsk(modName, dialog, removal.songs)) != null
    }

    private suspend fun start(intent: Intent) {
        withContext(Dispatchers.Main) { context.startActivityOrShowUnavailable(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** 按钮上的字，模组没有写时按要做的事来 */
    fun titleOf(action: ModAction): String =
        action.title ?: string(if (action.login) CoreCommonR.string.mod_login else CoreCommonR.string.mod_open_page_confirm)

    private fun paramsOf(text: String?): JsonObject = text?.let { Json.parseToJsonElement(it) as? JsonObject } ?: JsonObject(emptyMap())

    private fun string(id: Int): String = LanguageManager.applyLanguage(context).getString(id)

    private companion object {
        const val REFUSAL_QUIET_MILLIS = 4_000L
        const val CONSENT_WAIT_MILLIS = 60_000L
    }
}
