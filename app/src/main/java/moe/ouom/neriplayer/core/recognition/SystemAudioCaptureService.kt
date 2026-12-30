package moe.ouom.neriplayer.core.recognition

import android.app.Activity
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.platform.recognition.session.LiveAudio
import moe.ouom.neriplayer.platform.recognition.session.LiveAudioException

/**
 * 录系统声音期间的前台服务。
 *
 * 系统要求先有这种类型的前台服务，才肯把用户的授权换成 [MediaProjection]；
 * 用户多半要切到别的应用去放歌，也靠它让录音不被中断。
 */
@RequiresApi(Build.VERSION_CODES.Q)
class SystemAudioCaptureService : Service() {
    private var ready: Capture.Ready? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val consent = intent?.let { IntentCompat.getParcelableExtra(it, CONSENT, Intent::class.java) }
        if (consent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        val session = intent.getLongExtra(SESSION, 0)
        try {
            // 以前台服务的方式启动，就一定要先走到这一步，否则系统会让整个应用崩溃
            ServiceCompat.startForeground(
                this,
                RecognitionNotifications.CAPTURE_ID,
                RecognitionNotifications.ongoing(this, R.string.song_recognition_notification_listening, stopIntent(this)),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
            val now = capture.value
            if (now is Capture.Starting && now.session == session) connect(consent, session)
        } catch (error: RuntimeException) {
            NPLogger.w(TAG, "system audio refused: ${error.javaClass.simpleName} ${error.message}")
            if (capture.value.let { it is Capture.Starting && it.session == session }) capture.value = Capture.Ended
        }
        // 这一次还没起来就不要了；要是别的窗口正在录，服务得留着
        if (capture.value is Capture.Ended) stopSelf()
        return START_NOT_STICKY
    }

    private fun connect(consent: Intent, session: Long) {
        val manager = getSystemService(MediaProjectionManager::class.java)
        val granted = checkNotNull(manager.getMediaProjection(Activity.RESULT_OK, consent)) { "No projection" }
        val connected = Capture.Ready(session, granted)
        granted.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = onProjectionStopped(connected)
        }, Handler(Looper.getMainLooper()))
        // 应用开了两个窗口、另一个窗口还在录时，以后来的为准
        ready?.release()
        ready = connected
        capture.value = connected
    }

    internal fun onProjectionStopped(stopped: Capture.Ready) {
        when {
            // 旧的那次停下，不能带走新的
            capture.value !== stopped -> Unit
            // 录够以后自己收的。服务还要留着等答复，通知不能再说正在听
            stopped.released -> RecognitionNotifications.showMatching(this, stopIntent(this))
            // 用户从状态栏收回录制，就是不听了
            else -> stopSelf()
        }
    }

    override fun onDestroy() {
        ready?.release()
        // 上一次的服务可能收尾得晚，不能把新一次的状态改掉
        if (capture.value === ready) capture.value = Capture.Ended
        super.onDestroy()
    }

    internal sealed interface Capture {
        /** [session] 是哪一次识别要的：应用可以开几个窗口，各停各的 */
        class Starting(val session: Long) : Capture

        class Ready(val session: Long, val projection: MediaProjection) : Capture {
            @Volatile
            var released = false
                private set

            /** 收起录制，状态栏上不再显示正在共享屏幕；服务不跟着停 */
            fun release() {
                released = true
                projection.stop()
            }
        }

        data object Ended : Capture
    }

    internal companion object {
        private const val TAG = "SystemAudioCapture"
        private const val CONSENT = "consent"
        private const val SESSION = "session"
        private val sessions = AtomicLong()

        /** 同一时间只有一次识别，进程里只需要记一份 */
        val capture = MutableStateFlow<Capture>(Capture.Ended)

        fun newSession(): Long = sessions.incrementAndGet()

        fun start(context: Context, consent: Intent, session: Long) {
            capture.value = Capture.Starting(session)
            ContextCompat.startForegroundService(
                context,
                Intent(context, SystemAudioCaptureService::class.java).putExtra(CONSENT, consent).putExtra(SESSION, session)
            )
        }

        /** 只停 [session] 这一次，别的窗口正在录的不去动 */
        fun stop(context: Context, session: Long) {
            val now = capture.value
            if (now is Capture.Starting) {
                // 服务还没起来时不能直接停，让它起来之后自己退出
                if (now.session == session) capture.compareAndSet(now, Capture.Ended)
            } else if (now !is Capture.Ready || now.session == session) {
                context.stopService(Intent(context, SystemAudioCaptureService::class.java))
            }
        }

        /** 不带授权的启动就是停止 */
        fun stopIntent(context: Context) = Intent(context, SystemAudioCaptureService::class.java)
    }
}

private val serviceStartTimeout = 5.seconds

/** 用户同意录制之后的系统声音；[consent] 是系统授权页交回的结果，只能用一次 */
@RequiresApi(Build.VERSION_CODES.Q)
internal class SystemAudio(private val context: Context, private val consent: Intent) : LiveAudio {
    override val sampleRate: Int = RECORD_RATE
    private val session = SystemAudioCaptureService.newSession()

    override suspend fun listen(onAudio: (samples: FloatArray, count: Int) -> Boolean) {
        try {
            try {
                SystemAudioCaptureService.start(context, consent, session)
            } catch (error: IllegalStateException) {
                // 授权页关掉的同时应用被切到后台，系统就不让启动前台服务了
                throw LiveAudioException("Capture service was not allowed to start", error)
            }
            val ready = awaitCapture()
            coroutineScope {
                val recording = launch {
                    playbackAudio(ready.projection).listen { samples, count ->
                        // 录够之后只收起录制，服务留到得出结果：切到后台的应用没有它，等答复时会被系统冻住
                        onAudio(samples, count).also { more -> if (!more) ready.release() }
                    }
                }
                SystemAudioCaptureService.capture.first { it !== ready }
                recording.cancel()
            }
        } finally {
            SystemAudioCaptureService.stop(context, session)
        }
    }

    private suspend fun awaitCapture(): SystemAudioCaptureService.Capture.Ready {
        val capture = withTimeoutOrNull(serviceStartTimeout) {
            SystemAudioCaptureService.capture.first {
                it !is SystemAudioCaptureService.Capture.Starting || it.session != session
            }
        }
        return (capture as? SystemAudioCaptureService.Capture.Ready)?.takeIf { it.session == session }
            ?: throw LiveAudioException("System audio is not available")
    }
}
