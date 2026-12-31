package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.mod.page.ModHomeSection
import moe.ouom.neriplayer.mod.broker.AppPage
import moe.ouom.neriplayer.mod.broker.ModRemoval
import moe.ouom.neriplayer.mod.broker.ModScreen
import moe.ouom.neriplayer.mod.broker.ModSnackbar
import moe.ouom.neriplayer.mod.broker.ModSnackbarEnd
import moe.ouom.neriplayer.mod.broker.data.ModConsentAction
import moe.ouom.neriplayer.mod.broker.data.ModConsentRequest
import moe.ouom.neriplayer.mod.consent.ModConsent
import moe.ouom.neriplayer.mod.consent.ModConsentAnswer
import moe.ouom.neriplayer.mod.consent.ModWish
import moe.ouom.neriplayer.mod.dialog.ModDialog
import moe.ouom.neriplayer.mod.dialog.ModProgress
import moe.ouom.neriplayer.mod.hook.ModRefusal
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission

enum class ModNoticeKind {
    /** 模组说的话，[ModNotice.modName] 一定要一起显示，用户才知道不是应用在说 */
    MESSAGE,
    COPIED, REFUSED_PLAY, REFUSED_DOWNLOAD,
    /** 队列里每一首都不让放 */
    REFUSED_QUEUE,
    FAILED,
    /** 来源在放这首歌时想说的话，例如只有试听的原因 */
    FROM_SOURCE,
    /** 应用里已经改好，平台账号里没有改成 */
    NOT_SAVED, NOT_LIKED,
    /** 电台暂时没有歌可以接着放 */
    RADIO_EMPTY,
    /** 电台给的歌都在用户的「不喜欢」名单里 */
    RADIO_DISLIKED
}

/** 底部冒出来的一句话。[text] 是模组说的话或歌名 */
data class ModNotice(val kind: ModNoticeKind, val modName: String = "", val text: String = "", val trouble: ModTrouble? = null, val follow: ModFollow? = null)

enum class ModQuestionKind {
    /** 标题和内容都是模组写的 */
    DIALOG,
    /** 模组想打开网页，[ModQuestion.message] 是完整地址 */
    OPEN_PAGE,
    /** 从平台账号里删歌：[ModQuestion.title] 是歌单名，[ModQuestion.platform] 是平台，[ModQuestion.lines] 是要删的歌 */
    REMOVE_FROM_PLAYLIST,
    /** 在平台账号里取消喜欢 */
    UNLIKE,
    /** 模组用到一项没有给它的权限：[ModQuestion.right] 是编号，[ModQuestion.reason] 是模组写的理由 */
    GRANT_RIGHT,
    /** 模组想打开自己的一个开关，标题和说明都是模组写的 */
    TURN_ON_OPTION,
    /** 删掉一张本地歌单：[ModQuestion.title] 是歌单名，[ModQuestion.count] 是里面有几首 */
    DELETE_PLAYLIST,
    /** 删掉下载好的文件，[ModQuestion.lines] 是歌名 */
    DELETE_DOWNLOADS,
    START_DOWNLOADS
}

/** 交给下载管理做的一件事，用户已经同意了。做完调用一次 [finish]，说成了几首 */
class ModDownloadJob internal constructor(val songs: List<Song>) {
    private val result = CompletableDeferred<Int>()

    fun finish(count: Int) {
        result.complete(count)
    }

    internal suspend fun await(): Int = result.await()
}

/** 模组的一条提示，可以带一个按钮。不管怎么没的，都要告诉这里一次 */
class ModSnack internal constructor(val modName: String, private val given: ModSnackbar) {
    private val end = CompletableDeferred<ModSnackbarEnd>()
    val text: String get() = given.text
    val shapes: List<ModShape> = given.icon?.shapes().orEmpty()
    val action: String? get() = given.action
    val seconds: Double get() = given.millis / 1_000.0
    val tone: ModTone = ModTone.entries[given.tone.ordinal]

    fun press() {
        end.complete(ModSnackbarEnd.Action)
    }

    /** 被别的提示盖掉了 */
    fun dismiss() {
        end.complete(ModSnackbarEnd.Dismissed)
    }

    internal suspend fun await(): ModSnackbarEnd = withTimeoutOrNull(given.millis) { end.await() } ?: ModSnackbarEnd.Timeout
}

/** 模组和它的操作要显示出来的东西，由界面实现，除了震动都在主线程调用 */
interface ModSurface {
    fun say(notice: ModNotice)

    /** null 表示收起正在显示的那个，不管用户答没答 */
    fun show(question: ModQuestion?)
    fun show(snack: ModSnack)
    fun copy(text: String)
    fun open(url: String)
    fun share(text: String)

    /** 排进平时的下载队列，其他管下载的模组照样会过问。数的是真的排进去的 */
    fun startDownloads(job: ModDownloadJob)

    /** 连同文件一起删 */
    fun deleteDownloads(job: ModDownloadJob)

    /** 新的一次接替还没有震完的。返回有没有震。可能在任何线程上调用，下面那个也是 */
    fun vibrate(beats: List<ModBuzzBeat>): Boolean

    /** 这台设备能震，用户也没有关掉震动 */
    fun canVibrate(): Boolean

    /** 响一下模组自己带的提示音，新的接替还没响完的。放不了时返回原因。在后台线程上调用 */
    fun playSound(sound: PlatformData, volume: Float): String?

    /** 正在做的一件事，null 表示收起。盖着它的弹窗关掉以后还要看得到 */
    fun showWork(work: ModWork?)

    fun open(page: ModPageLink)

    /** 打开这个模组的登录窗口 */
    fun signIn(modId: String)

    /** 打开播放页的某一处。没有歌时什么也不做 */
    fun open(spot: ModPlayerSpot)

    /** 首页现在有哪些块，按用户排好的先后 */
    fun homeFacts(): List<HomeFact>
}

/** 模组能打开的应用自己的页面。[COVER] 是全屏看封面 */
enum class ModPlayerSpot { PLAYER, COVER, LYRICS, QUEUE }

/** 同一时间只有一个弹窗，后来的排队 */
internal class HostScreen(
    private val main: CoroutineDispatcher, private val ui: CoroutineScope, private val nowMs: () -> Long, private val launch: (suspend () -> Unit) -> Unit
) : ModScreen {
    /** 界面还没准备好时，模组的弹窗按关掉处理 */
    @Volatile
    var surface: ModSurface? = null
    private val turn = Mutex()

    /** 只在主线程上碰 */
    private val refusals = HashMap<ModHook, Long>()

    override fun toast(modName: String, message: String) = say(ModNotice(ModNoticeKind.MESSAGE, modName, message))

    /** 几条同时来时一条一条地显示 */
    private val snacks = Mutex()

    override suspend fun snackbar(modName: String, snackbar: ModSnackbar): ModSnackbarEnd = snacks.withLock {
        withContext(main) {
            val shown = surface?.takeIf { visible } ?: return@withContext ModSnackbarEnd.Dismissed
            ModSnack(modName, snackbar).also(shown::show).await()
        }
    }

    fun say(notice: ModNotice) = launch { withContext(main) { surface?.say(notice) } }

    /** 一次下载很多首时可能连着拦下好几首，说一次就够了。只有真的说了才重新计时 */
    fun refused(refusal: ModRefusal) = launch {
        withContext(main) {
            val last = refusals[refusal.hook]
            if (!visible || last != null && nowMs() - last < REFUSAL_QUIET_MS) return@withContext
            refusals[refusal.hook] = nowMs()
            val kind = if (refusal.hook == ModHook.BeforeDownload) ModNoticeKind.REFUSED_DOWNLOAD else ModNoticeKind.REFUSED_PLAY
            surface?.say(ModNotice(kind, refusal.modName, refusal.title))
        }
    }

    /** 应用是不是正在用户眼前。在后台自动切歌时不弹提示 */
    val isShown = MutableStateFlow(false)
    override val visible: Boolean get() = isShown.value && surface != null

    /** 等太久说明人已经走开，算没有同意，不让弹窗一直挡着 */
    override suspend fun consent(question: ModConsent): ModConsentAnswer {
        val name = question.mod.manifest.name
        val request = when (val wish = question.wish) {
            is ModWish.Permission -> {
                // iOS 上开了也没有用的那些不问，不然用户同意了还是做不到
                if (wish.permission in unsupportedOnApple) return ModConsentAnswer.Deny
                val hosts = if (wish.permission == ModPermission.Network) question.mod.manifest.networkHosts + question.mod.serverHosts else emptyList()
                ModQuestion(
                    ModQuestionKind.GRANT_RIGHT, name, ModDialog(""), lines = hosts, right = wish.permission.id, reason = question.reason, canMute = question.canMute
                )
            }
            is ModWish.Option -> ModQuestion(
                ModQuestionKind.TURN_ON_OPTION, name, ModDialog(wish.setting.title, wish.setting.description), reason = question.reason, canMute = question.canMute
            )
        }
        return when (withTimeoutOrNull(CONSENT_WAIT_MS) { ask(request) }) {
            null -> ModConsentAnswer.Deny
            ModQuestion.MUTED -> ModConsentAnswer.Never
            else -> ModConsentAnswer.Allow
        }
    }

    /** 会删掉文件、歌单，或者要用流量的事 */
    suspend fun confirm(modName: String, request: ModConsentRequest): Boolean {
        val kind = when (request.action) {
            ModConsentAction.DeletePlaylist -> ModQuestionKind.DELETE_PLAYLIST
            ModConsentAction.DeleteDownloads -> ModQuestionKind.DELETE_DOWNLOADS
            ModConsentAction.StartDownloads -> ModQuestionKind.START_DOWNLOADS
        }
        val names = request.songs.map { listOf(it.name, it.artist).filter(String::isNotBlank).joinToString(" - ") }
        return ask(ModQuestion(kind, modName, ModDialog(request.title), lines = names, count = request.songCount)) != null
    }

    /** 把 [songs] 交给下载管理，返回做成了几首。应用还没开好时做不了 */
    suspend fun hand(songs: List<Song>, task: ModSurface.(ModDownloadJob) -> Unit): Int {
        val job = ModDownloadJob(songs)
        withContext(main) { (surface ?: throw IOException("the app is not ready yet, try again later")).task(job) }
        return job.await()
    }

    /** 每个模组最多一个，只画最后开的那个 */
    private val works = ArrayList<ModWork>()

    override suspend fun progress(modName: String, progress: ModProgress) = withContext(main) {
        val work = ModWork(modName, progress, ui)
        works += work
        surface?.showWork(work)
        try {
            work.awaitCancel()
        } finally {
            works -= work
            surface?.showWork(works.lastOrNull())
        }
    }

    override fun show(page: AppPage) = launch { withContext(main) { surface?.open(ModPlayerSpot.entries[page.ordinal]) } }

    override suspend fun homeSections(): List<ModHomeSection> =
        withContext(main) { surface?.homeFacts().orEmpty() }.map { ModHomeSection(it.id, it.title, it.isVisible) }

    override fun openPage(modId: String, target: ModPageTarget) = launch { withContext(main) { surface?.open(ModPageLink(modId, target)) } }

    fun signIn(modId: String) = launch { withContext(main) { surface?.signIn(modId) } }

    override suspend fun ask(modName: String, dialog: ModDialog): JsonElement? = ask(ModQuestion(ModQuestionKind.DIALOG, modName, dialog))

    suspend fun ask(question: ModQuestion): JsonElement? = turn.withLock {
        withContext(main) {
            val shown = surface ?: return@withContext null
            shown.show(question)
            try {
                question.await()
            } finally {
                // 模组中途被停用时，还没回答的弹窗也一起收走
                shown.show(null)
            }
        }
    }

    override suspend fun copy(modName: String, text: String) = withContext(main) {
        surface?.copy(text)
        surface?.say(ModNotice(ModNoticeKind.COPIED, modName))
        Unit
    }

    override suspend fun open(modName: String, url: String): Boolean {
        if (ask(ModQuestion(ModQuestionKind.OPEN_PAGE, modName, ModDialog("", url))) == null) return false
        withContext(main) { surface?.open(url) }
        return true
    }

    override suspend fun share(text: String) = withContext(main) {
        surface?.share(text)
        Unit
    }

    override suspend fun confirmRemoval(modName: String, removal: ModRemoval): Boolean {
        val kind = if (removal.playlist == null) ModQuestionKind.UNLIKE else ModQuestionKind.REMOVE_FROM_PLAYLIST
        return ask(ModQuestion(kind, modName, ModDialog(removal.playlist.orEmpty()), removal.platform, removal.songs)) != null
    }

    private companion object {
        const val REFUSAL_QUIET_MS = 4_000L
        const val CONSENT_WAIT_MS = 60_000L
    }
}
