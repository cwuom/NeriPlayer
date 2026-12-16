package moe.ouom.neriplayer.activity.auth

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseQrLoginChannel
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseQrLoginSession
import moe.ouom.neriplayer.platform.netease.api.auth.NeteaseQrLoginClient
import moe.ouom.neriplayer.network.weblogin.ForegroundWebLoginGuard
import moe.ouom.neriplayer.data.auth.web.normalizeNeteaseWebLoginCookies
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.util.platform.lockPortraitIfPhone
import moe.ouom.neriplayer.activity.enableNeriEdgeToEdge
import org.json.JSONObject
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

internal fun shouldPollNeteaseQrLogin(
    lifecycleState: Lifecycle.State,
    hasReturned: Boolean
): Boolean {
    return !hasReturned && lifecycleState.isAtLeast(Lifecycle.State.STARTED)
}

class NeteaseQrLoginActivity : ComponentActivity() {

    companion object {
        const val RESULT_COOKIE = "result_cookie_map_json"
        private const val LOG_TAG = "NERI-NeteaseQrLogin"
        private const val POLL_INTERVAL_MS = 1_000L
        private const val QR_SIZE_DP = 216
        private const val STATE_QR_SESSION = "netease_qr_session"
    }

    private val qrClient by lazy { NeteaseQrLoginClient(this) }
    private var foregroundWebLoginToken: AutoCloseable? = null
    private var pollJob: Job? = null
    private var hasReturned = false
    private lateinit var qrImage: ImageView
    private lateinit var statusText: TextView
    private lateinit var hintText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var retryButton: MaterialButton
    private lateinit var webFallbackButton: MaterialButton
    private var pollRound: Int = 0
    private val tolerance = NeteaseQrPollTolerance()

    /** 正在轮询的二维码；置空表示这张码已经有了结论，回到前台也不再接着查 */
    private var currentSession: NeteaseQrLoginSession? = null
    private var sessionCreatedAtMs: Long = 0L

    /** 下一张码先试哪套接口；某一套不行时换成另一套 */
    private var preferredChannel = NeteaseQrLoginChannel.WEB

    private val webLoginLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        NPLogger.i(LOG_TAG, "Web fallback resultCode=${result.resultCode}")
        if (result.resultCode == RESULT_OK) {
            hasReturned = true
            setResult(RESULT_OK, result.data)
            finish()
            return@registerForActivityResult
        }
        if (!hasReturned) {
            startQrLogin()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installLoginRoute()
        lockPortraitIfPhone()
        enableNeriEdgeToEdge()
        foregroundWebLoginToken = ForegroundWebLoginGuard.enter("netease")

        buildLayout()
        // 去网易云扫码时本页可能被系统回收，重建后接着查原来那张码，否则用户刚扫的就作废了
        startQrLogin(
            restored = decodeNeteaseQrSavedSession(
                savedInstanceState?.getString(STATE_QR_SESSION),
                System.currentTimeMillis()
            )
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val session = currentSession ?: return
        outState.putString(
            STATE_QR_SESSION,
            encodeNeteaseQrSavedSession(
                NeteaseQrSavedSession(session, qrClient.restorableCookies(session), sessionCreatedAtMs)
            )
        )
    }

    override fun onDestroy() {
        pollJob?.cancel()
        foregroundWebLoginToken?.close()
        foregroundWebLoginToken = null
        NPLogger.i(LOG_TAG, "QR login activity destroyed: returned=$hasReturned, pollRounds=$pollRound")
        super.onDestroy()
    }

    private fun buildLayout() {
        val root = CoordinatorLayout(this).apply {
            fitsSystemWindows = false
        }
        val surface = root.materialColor(com.google.android.material.R.attr.colorSurface, Color.WHITE)
        val onSurface = root.materialColor(com.google.android.material.R.attr.colorOnSurface, Color.BLACK)
        val surfaceVariant = root.materialColor(
            com.google.android.material.R.attr.colorSurfaceVariant,
            Color.rgb(244, 241, 246)
        )
        val onSurfaceVariant = root.materialColor(
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            Color.DKGRAY
        )
        val primary = root.materialColor(androidx.appcompat.R.attr.colorPrimary, Color.rgb(199, 37, 53))
        val onPrimary = root.materialColor(com.google.android.material.R.attr.colorOnPrimary, Color.WHITE)
        val softPrimary = ColorUtils.blendARGB(surface, primary, 0.12f)
        val softSurface = ColorUtils.blendARGB(surface, surfaceVariant, 0.18f)

        root.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(softPrimary, softSurface, surface)
        )

        val appBar = AppBarLayout(this).apply {
            layoutParams = CoordinatorLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setBackgroundColor(Color.TRANSPARENT)
            elevation = 0f
            stateListAnimator = null
        }
        appBar.addView(
            MaterialToolbar(this).apply {
                title = getString(CoreCommonR.string.netease_qr_login)
                setNavigationIcon(R.drawable.ic_arrow_back_24)
                setNavigationOnClickListener { finish() }
                setBackgroundColor(Color.TRANSPARENT)
            }
        )

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(24.dp(), 22.dp(), 24.dp(), 48.dp())
        }
        val qrCardSizePx = minOf(240.dp(), resources.displayMetrics.widthPixels - 96.dp()).coerceAtLeast(204.dp())
        val qrImageSizePx = minOf(QR_SIZE_DP.dp(), qrCardSizePx - 24.dp()).coerceAtLeast(180.dp())
        val actionWidthPx = minOf(420.dp(), resources.displayMetrics.widthPixels - 48.dp()).coerceAtLeast(228.dp())

        val titleText = TextView(this).apply {
            text = getString(CoreCommonR.string.netease_qr_login_title)
            gravity = Gravity.CENTER
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
        }
        val subtitleText = TextView(this).apply {
            text = getString(CoreCommonR.string.netease_qr_login_subtitle)
            gravity = Gravity.CENTER
            textSize = 14f
            setLineSpacing(2.dp().toFloat(), 1f)
            setTextColor(onSurfaceVariant)
        }

        val qrCard = MaterialCardView(this).apply {
            radius = 28.dp().toFloat()
            cardElevation = 2.dp().toFloat()
            strokeWidth = 0
            setCardBackgroundColor(Color.WHITE)
            useCompatPadding = false
            preventCornerOverlap = true
            layoutParams = LinearLayout.LayoutParams(qrCardSizePx, qrCardSizePx).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        qrImage = ImageView(this).apply {
            background = roundedBackground(Color.WHITE, 22.dp())
            clipToOutline = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = false
            setPadding(2.dp(), 2.dp(), 2.dp(), 2.dp())
            layoutParams = FrameLayout.LayoutParams(qrImageSizePx, qrImageSizePx, Gravity.CENTER)
        }
        qrCard.addView(qrImage)
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleSmall).apply {
            isIndeterminate = true
            visibility = View.GONE
            indeterminateTintList = ColorStateList.valueOf(primary)
            layoutParams = FrameLayout.LayoutParams(42.dp(), 42.dp(), Gravity.CENTER)
        }
        qrCard.addView(progressBar)

        statusText = TextView(this).apply {
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = 15f
            setPadding(16.dp(), 9.dp(), 16.dp(), 9.dp())
            setTextColor(primary)
            background = roundedBackground(ColorUtils.blendARGB(surface, primary, 0.11f), 20.dp())
        }
        hintText = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 14f
            setLineSpacing(3.dp().toFloat(), 1f)
            setTextColor(onSurfaceVariant)
        }
        retryButton = MaterialButton(this).apply {
            text = getString(CoreCommonR.string.netease_qr_login_retry)
            cornerRadius = 20.dp()
            minHeight = 52.dp()
            insetTop = 0
            insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(primary)
            setTextColor(onPrimary)
            setOnClickListener { startQrLogin() }
        }
        webFallbackButton = MaterialButton(this).apply {
            text = getString(CoreCommonR.string.netease_qr_login_web_fallback)
            cornerRadius = 20.dp()
            minHeight = 50.dp()
            insetTop = 0
            insetBottom = 0
            strokeWidth = 0
            backgroundTintList = ColorStateList.valueOf(ColorUtils.blendARGB(surface, primary, 0.10f))
            setTextColor(primary)
            setOnClickListener { openWebFallback() }
        }

        content.addView(titleText, matchWidthWrapHeight())
        content.addVerticalSpace(8)
        content.addView(subtitleText, matchWidthWrapHeight())
        content.addVerticalSpace(22)
        content.addView(qrCard)
        content.addVerticalSpace(14)
        content.addView(statusText, wrapContentCentered())
        content.addVerticalSpace(10)
        content.addView(hintText, fixedWidthWrapHeight(actionWidthPx))
        content.addVerticalSpace(16)
        content.addView(retryButton, fixedWidthWrapHeight(actionWidthPx))
        content.addVerticalSpace(10)
        content.addView(webFallbackButton, fixedWidthWrapHeight(actionWidthPx))

        val scrollView = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            layoutParams = CoordinatorLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply {
                behavior = AppBarLayout.ScrollingViewBehavior()
            }
            addView(content)
        }

        root.addView(scrollView)
        root.addView(appBar)
        appBar.bringToFront()
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val status = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            appBar.updatePadding(top = status.top)
            scrollView.updatePadding(bottom = nav.bottom + 16.dp())
            insets
        }
    }

    /**
     * [restored] 不为空时接着用它，不重新生成。[automaticHintRes] 不为空表示这次是自动换码，
     * 用它向用户说明原因，并且不清零自动换码的额度。
     */
    private fun startQrLogin(restored: NeteaseQrSavedSession? = null, automaticHintRes: Int? = null) {
        pollJob?.cancel()
        currentSession = null
        if (automaticHintRes == null) tolerance.reset()
        pollRound = 0
        NPLogger.i(
            LOG_TAG,
            "Start QR login restored=${restored != null} automatic=${automaticHintRes != null} channel=$preferredChannel"
        )
        pollJob = lifecycleScope.launch {
            val session = restored?.let(::resumeSavedSession) ?: createSessionOrNull() ?: return@launch
            hintText.text = getString(automaticHintRes ?: CoreCommonR.string.netease_qr_login_hint)
            val bitmap = withContext(Dispatchers.Default) {
                createQrBitmap(session.qrContent, QR_SIZE_DP.dp())
            }
            qrImage.setImageBitmap(bitmap)
            setLoadingState(false)
            setStatus(getString(CoreCommonR.string.netease_qr_login_waiting))
            currentSession = session
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                pollQrLogin(session)
            }
        }
    }

    /** 接不上（客户端接口的码缺了设备号）时返回 null，调用方重新出码 */
    private fun resumeSavedSession(saved: NeteaseQrSavedSession): NeteaseQrLoginSession? {
        qrClient.reset()
        if (!qrClient.restoreSession(saved.session, saved.cookies)) return null
        sessionCreatedAtMs = saved.createdAtMs
        return saved.session
    }

    private suspend fun createSessionOrNull(): NeteaseQrLoginSession? {
        qrClient.reset()
        setLoadingState(true)
        setStatus(getString(CoreCommonR.string.netease_qr_login_loading))
        qrImage.setImageDrawable(null)
        val session = try {
            val rejected = tolerance.rejectedChannels()
            withContext(Dispatchers.IO) { qrClient.createSession(preferredChannel, excluded = rejected) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            setLoadingState(false)
            setErrorStatus(getString(CoreCommonR.string.netease_qr_login_failed, error.readableMessage()))
            NPLogger.w(LOG_TAG, "Create QR login session failed", error)
            return null
        }
        sessionCreatedAtMs = System.currentTimeMillis()
        NPLogger.i(
            LOG_TAG,
            "QR session ready channel=${session.channel} keyLength=${session.key.length} " +
                "chainId=${session.chainId} ydDeviceTokenLength=${session.ydDeviceToken.length} " +
                "seedCookieKeys=${session.seedCookieKeys}"
        )
        return session
    }

    private suspend fun pollQrLogin(session: NeteaseQrLoginSession) {
        while (currentSession === session && shouldPollNeteaseQrLogin(lifecycle.currentState, hasReturned)) {
            pollRound += 1
            val outcome = try {
                classifyNeteaseQrCheck(withContext(Dispatchers.IO) { qrClient.checkLogin(session) })
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(LOG_TAG, "Check QR login failed round=$pollRound", error)
                NeteaseQrPollOutcome.Glitch(error.readableMessage())
            }
            NPLogger.d(LOG_TAG, "Poll round=$pollRound outcome=${outcome.javaClass.simpleName}")
            val nextDelayMs = handlePollOutcome(session, outcome) ?: return
            delay(nextDelayMs.milliseconds)
        }
    }

    /** 返回下一轮轮询前要等多久；返回 null 表示这张码到此为止 */
    private fun handlePollOutcome(session: NeteaseQrLoginSession, outcome: NeteaseQrPollOutcome): Long? = when (outcome) {
        NeteaseQrPollOutcome.Waiting -> {
            tolerance.onHealthyPoll()
            setStatus(getString(CoreCommonR.string.netease_qr_login_waiting))
            POLL_INTERVAL_MS
        }
        NeteaseQrPollOutcome.Scanned -> {
            tolerance.onHealthyPoll()
            setStatus(getString(CoreCommonR.string.netease_qr_login_scanned))
            POLL_INTERVAL_MS
        }
        is NeteaseQrPollOutcome.Confirmed ->
            if (finishWithCookies(outcome.cookies)) null else retryOrGiveUp(session, incompleteCookieMessage())
        NeteaseQrPollOutcome.ConfirmedWithoutCredential -> retryOrGiveUp(session, incompleteCookieMessage())
        NeteaseQrPollOutcome.Expired -> {
            if (tolerance.tryAutoRefresh()) {
                NPLogger.i(LOG_TAG, "QR expired, refreshing automatically")
                startQrLogin(automaticHintRes = CoreCommonR.string.netease_qr_login_auto_refreshed)
            } else {
                currentSession = null
                setErrorStatus(getString(CoreCommonR.string.netease_qr_login_expired))
            }
            null
        }
        is NeteaseQrPollOutcome.Rejected -> {
            switchChannelAfterRejection(session, outcome.message)
            null
        }
        is NeteaseQrPollOutcome.Glitch ->
            retryOrGiveUp(session, getString(CoreCommonR.string.netease_qr_login_failed, outcome.message))
    }

    /** 这套接口被网易云拒了：另一套还没试过就自动换过去出一张新码，都试过了才报错 */
    private fun switchChannelAfterRejection(session: NeteaseQrLoginSession, message: String) {
        val next = tolerance.channelAfterRejection(session.channel)
        NPLogger.w(LOG_TAG, "QR login rejected on ${session.channel}: $message, next=$next")
        preferredChannel = session.channel.other()
        if (next != null) {
            startQrLogin(automaticHintRes = CoreCommonR.string.netease_qr_login_channel_switched)
        } else {
            currentSession = null
            setErrorStatus(getString(CoreCommonR.string.netease_qr_login_failed, message))
        }
    }

    private fun incompleteCookieMessage() = getString(CoreCommonR.string.netease_qr_login_cookie_incomplete)

    /** 这张码先留着重试；连续失败到上限才判它失败，把 [failureText] 亮给用户 */
    private fun retryOrGiveUp(session: NeteaseQrLoginSession, failureText: String): Long? {
        val delayMs = tolerance.nextRetryDelayMs()
        if (delayMs == null) {
            currentSession = null
            // 用户再点刷新时换另一套接口试
            preferredChannel = session.channel.other()
            setErrorStatus(failureText)
            return null
        }
        NPLogger.w(LOG_TAG, "QR poll will retry in ${delayMs}ms: $failureText")
        setStatus(getString(CoreCommonR.string.netease_qr_login_retrying))
        return delayMs
    }

    /** 凭据齐全就带着结果关页并返回 true；不齐返回 false，由调用方决定重试还是报错 */
    private fun finishWithCookies(cookies: Map<String, String>): Boolean {
        val normalized = normalizeNeteaseWebLoginCookies(cookies)
        NPLogger.d(
            LOG_TAG,
            "Finish with cookies rawKeys=${cookies.keys} normalizedKeys=${normalized.keys} " +
                "hasMusicU=${normalized["MUSIC_U"].isNullOrBlank().not()} hasCsrf=${normalized["__csrf"].isNullOrBlank().not()}"
        )
        if (normalized["MUSIC_U"].isNullOrBlank()) {
            NPLogger.w(LOG_TAG, "QR login confirmed but cookie is incomplete, keys=${cookies.keys}")
            return false
        }

        hasReturned = true
        currentSession = null
        val json = JSONObject().apply {
            normalized.forEach { (key, value) -> put(key, value) }
        }.toString()
        setResult(RESULT_OK, Intent().putExtra(RESULT_COOKIE, json))
        NPLogger.i(LOG_TAG, "QR login OK, cookie keys=${normalized.keys}")
        finish()
        return true
    }

    private fun openWebFallback() {
        pollJob?.cancel()
        currentSession = null
        NPLogger.i(LOG_TAG, "Open web fallback login")
        webLoginLauncher.launch(loginIntent(this, NeteaseWebLoginActivity::class.java))
    }

    private fun setLoadingState(loading: Boolean) {
        progressBar.visibility = if (loading) View.VISIBLE else View.GONE
        retryButton.isEnabled = !loading
        webFallbackButton.isEnabled = true
    }

    private fun setStatus(text: String) {
        // 轮询每轮都会重设同一句状态，只记变化
        if (statusText.text?.toString() != text) NPLogger.i(LOG_TAG, "UI status=$text")
        statusText.text = text
        val surface = statusText.materialColor(com.google.android.material.R.attr.colorSurface, Color.WHITE)
        val primary = statusText.materialColor(androidx.appcompat.R.attr.colorPrimary, Color.rgb(199, 37, 53))
        statusText.setTextColor(primary)
        statusText.background = roundedBackground(ColorUtils.blendARGB(surface, primary, 0.11f), 20.dp())
    }

    private fun setErrorStatus(text: String) {
        statusText.text = text
        NPLogger.w(LOG_TAG, "UI error=$text")
        val error = statusText.materialColor(androidx.appcompat.R.attr.colorError, Color.RED)
        val surface = statusText.materialColor(com.google.android.material.R.attr.colorSurface, Color.WHITE)
        statusText.setTextColor(error)
        statusText.background = roundedBackground(
            ColorUtils.blendARGB(surface, error, 0.12f),
            20.dp()
        )
    }

    private fun createQrBitmap(content: String, sizePx: Int): Bitmap {
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 1,
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val pixels = IntArray(sizePx * sizePx)
        for (y in 0 until sizePx) {
            val rowOffset = y * sizePx
            for (x in 0 until sizePx) {
                pixels[rowOffset + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
            }
        }
        return createBitmap(sizePx, sizePx).apply {
            setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
        }
    }

    private fun Throwable.readableMessage(): String {
        return message ?: javaClass.simpleName
    }

    private fun LinearLayout.addVerticalSpace(heightDp: Int) {
        addView(
            View(context),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                heightDp.dp()
            )
        )
    }

    private fun matchWidthWrapHeight(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun fixedWidthWrapHeight(widthPx: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            widthPx,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
    }

    private fun wrapContentCentered(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
    }

    private fun View.materialColor(attr: Int, fallback: Int): Int {
        return MaterialColors.getColor(this, attr, fallback)
    }

    private fun roundedBackground(color: Int, radiusPx: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusPx.toFloat()
        }
    }

    private fun Int.dp(): Int {
        return (this * resources.displayMetrics.density).roundToInt()
    }
}
