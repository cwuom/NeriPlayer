package moe.ouom.neriplayer.core.player.audio.effects

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.mediaDeviceType
import moe.ouom.neriplayer.core.player.audio.mediaProductName
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsOutput
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute

private val UsbOutputTypes = setOf(
    AudioDeviceInfo.TYPE_USB_DEVICE,
    AudioDeviceInfo.TYPE_USB_HEADSET,
    AudioDeviceInfo.TYPE_USB_ACCESSORY
)
private val WiredOutputTypes = setOf(
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_LINE_ANALOG,
    AudioDeviceInfo.TYPE_LINE_DIGITAL,
    AudioDeviceInfo.TYPE_AUX_LINE
)
private val BluetoothOutputTypes = setOf(
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_HEARING_AID,
    AUDIO_DEVICE_TYPE_BLE_HEADSET,
    AUDIO_DEVICE_TYPE_BLE_SPEAKER,
    AUDIO_DEVICE_TYPE_BLE_BROADCAST
)
private val SpeakerOutputTypes = setOf(
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
    AUDIO_DEVICE_TYPE_BUILTIN_SPEAKER_SAFE
)
private const val AUDIO_DEVICE_TYPE_HDMI_EARC = 29
private val HdmiOutputTypes = setOf(AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AUDIO_DEVICE_TYPE_HDMI_EARC)
private val GenericHdmiName = Regex("""hdmi(?:[ _-]?(?:audio|e?arc))?""", RegexOption.IGNORE_CASE)
private val OtherOutputTypes = setOf(
    AudioDeviceInfo.TYPE_DOCK,
    AudioDeviceInfo.TYPE_FM
)

private const val AUDIO_DEVICE_TYPE_BLE_HEADSET = 26
private const val AUDIO_DEVICE_TYPE_BLE_SPEAKER = 27
private const val AUDIO_DEVICE_TYPE_BLE_BROADCAST = 30
private const val AUDIO_DEVICE_TYPE_BUILTIN_SPEAKER_SAFE = 24

private const val ACTION_STREAM_DEVICES_CHANGED = "android.media.STREAM_DEVICES_CHANGED_ACTION"
private const val EXTRA_VOLUME_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
private const val EXTRA_VOLUME_STREAM_DEVICES = "android.media.EXTRA_VOLUME_STREAM_DEVICES"

/** AudioSystem.DEVICE_OUT_* 位到 AudioDeviceInfo 类型，按媒体路由优先级排列 */
private val StreamDeviceBits = listOf(
    0x80 to AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    0x100 to AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    0x200 to AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    0x8000000 to AudioDeviceInfo.TYPE_HEARING_AID,
    0x20000000 to AUDIO_DEVICE_TYPE_BLE_HEADSET,
    0x4 to AudioDeviceInfo.TYPE_WIRED_HEADSET,
    0x8 to AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    0x20000 to AudioDeviceInfo.TYPE_LINE_ANALOG,
    0x80000 to AudioDeviceInfo.TYPE_LINE_DIGITAL,
    0x200000 to AudioDeviceInfo.TYPE_AUX_LINE,
    0x4000000 to AudioDeviceInfo.TYPE_USB_HEADSET,
    0x4000 to AudioDeviceInfo.TYPE_USB_DEVICE,
    0x2000 to AudioDeviceInfo.TYPE_USB_ACCESSORY,
    0x400 to AudioDeviceInfo.TYPE_HDMI,
    0x40000 to AudioDeviceInfo.TYPE_HDMI_ARC,
    0x800 to AudioDeviceInfo.TYPE_DOCK,
    0x1000 to AudioDeviceInfo.TYPE_DOCK,
    0x100000 to AudioDeviceInfo.TYPE_FM,
    0x2 to AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
    0x400000 to AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
)

/** 媒体流设备变化广播里的位掩码转成 AudioDeviceInfo 类型 */
internal fun audioOutputTypesForStreamDevices(devices: Int): List<Int> =
    // eARC 的设备值与 ARC 共用 0x40000 位。
    if (devices == 0x40001) listOf(AUDIO_DEVICE_TYPE_HDMI_EARC)
    else StreamDeviceBits.filter { (bit, _) -> devices and bit != 0 }.map { it.second }.distinct()

internal fun AudioOutputRoute.Companion.fromDeviceType(type: Int): AudioOutputRoute? = when (type) {
    in UsbOutputTypes -> AudioOutputRoute.USB
    in WiredOutputTypes -> AudioOutputRoute.WIRED
    in BluetoothOutputTypes -> AudioOutputRoute.BLUETOOTH
    in SpeakerOutputTypes -> AudioOutputRoute.SPEAKER
    in HdmiOutputTypes -> AudioOutputRoute.HDMI
    in OtherOutputTypes -> AudioOutputRoute.OTHER
    else -> null
}

/**
 * 没有系统路由结果时按媒体策略的常见优先级推断：
 * 蓝牙 > 有线 > USB > HDMI > 其他外接 > 内置扬声器
 */
internal fun resolveAudioOutputRoute(routedTypes: List<Int>, connectedTypes: Collection<Int>): AudioOutputRoute {
    // FM 输出只给收音机用，带收音机芯片的机型会把它常驻在输出列表里，媒体策略不会因此离开扬声器。
    val routed = routedTypes.filter { it != AudioDeviceInfo.TYPE_FM }.ifEmpty { routedTypes }
    routed.firstNotNullOfOrNull { AudioOutputRoute.fromDeviceType(it) }?.let { return it }
    val connected = connectedTypes
        .filter { it != AudioDeviceInfo.TYPE_FM }
        .mapNotNull { AudioOutputRoute.fromDeviceType(it) }
        .toSet()
    return listOf(
        AudioOutputRoute.BLUETOOTH,
        AudioOutputRoute.WIRED,
        AudioOutputRoute.USB,
        AudioOutputRoute.HDMI,
        AudioOutputRoute.OTHER
    ).firstOrNull { it in connected } ?: AudioOutputRoute.SPEAKER
}

/** 播放器还没启动时才推断路由，同类设备有多个时不能按连接顺序猜名字 */
fun resolveAudioOutputForDisplay(output: AudioEffectsOutput?, devices: Array<AudioDeviceInfo>): AudioEffectsOutput {
    if (output != null && !output.displayName.isNullOrBlank()) return output.forDisplay()
    val route = output?.route ?: resolveAudioOutputRoute(emptyList(), devices.map { it.mediaDeviceType })
    if (!route.supportsDeviceProfiles) return AudioEffectsOutput(route)
    val device = devices.singleOrNull { AudioOutputRoute.fromDeviceType(it.mediaDeviceType) == route }
    return AudioEffectsOutput.fromProductName(route, device?.outputProductName(route)).forDisplay()
}

// 系统可能用本机型号填充缺失的设备名，只在展示时隐藏，保留原来的音效配置键
private fun AudioEffectsOutput.forDisplay(): AudioEffectsOutput =
    if (route.supportsDeviceProfiles && displayName == Build.MODEL) AudioEffectsOutput(route) else this

private fun AudioDeviceInfo.outputProductName(route: AudioOutputRoute): String? {
    val name = mediaProductName() ?: return null
    if (route == AudioOutputRoute.HDMI && (name == Build.MODEL || GenericHdmiName.matches(name))) return null
    return name
}

internal class AudioOutputRouteMonitor(
    context: Context,
    private val onRouteChanged: (AudioEffectsOutput) -> Unit
) {
    private val appContext = context.applicationContext
    private val audioManager = try {
        appContext.getSystemService(AudioManager::class.java)
    } catch (_: RuntimeException) {
        null
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private var stopped = false
    private var track: AudioTrack? = null
    private var nativeOutput: AudioEffectsOutput? = null
    private var firstTrack = true
    private var playbackRouteListener: ((Boolean) -> Unit)? = null
    private val routingListener = AudioRouting.OnRoutingChangedListener { source ->
        if (source === track) refreshPlaybackRoute(initial = false)
    }

    private fun refreshPlaybackRoute(initial: Boolean) {
        refresh()
        if (!stopped && nativeOutput == null) playbackRouteListener?.invoke(initial)
    }

    /**
     * Media3 在播放线程上调用，播放状态和音效统一在主线程更新
     *
     * 路由监听必须就在播放线程上注册和移除。Media3 在这次调用返回后把音轨交给另一条线程释放，
     * 而系统的 AudioTrack 没有给移除监听和释放加同一把锁，两边撞上时原生回调会被释放两次，整个进程崩溃
     */
    fun onTrackPlayback(track: AudioTrack, playing: Boolean) {
        if (playing) listenTo(track) else stopListeningTo(track)
        mainHandler.post {
            if (stopped) return@post
            if (!playing) {
                // 重建音轨本身不会切换设备，等新路由再更新音效，避免反复触发 offload 重配。
                if (this.track === track) this.track = null
                return@post
            }
            this.track = track
            refreshPlaybackRoute(initial = firstTrack)
            firstTrack = false
        }
    }

    // 暂停后继续播放会再次进来，系统会忽略已经注册过的监听
    private fun listenTo(track: AudioTrack) {
        runCatching { track.addOnRoutingChangedListener(routingListener, mainHandler) }
            .onFailure { NPLogger.w("NERI-AudioEffects", "register track route listener failed", it) }
    }

    private fun stopListeningTo(track: AudioTrack) {
        runCatching { track.removeOnRoutingChangedListener(routingListener) }
            .onFailure { NPLogger.w("NERI-AudioEffects", "remove track route listener failed", it) }
    }

    /** 尚无系统音轨时无法推断卸载状态，尤其是起播时 */
    fun offloadedPlayback(): Boolean? {
        if (nativeOutput != null || Build.VERSION.SDK_INT < 29) return false
        val current = track ?: return null
        return try {
            current.isOffloadedPlayback
        } catch (_: RuntimeException) {
            null
        }
    }

    fun onNativeOutputChanged(output: AudioEffectsOutput?) {
        if (stopped || output == nativeOutput) return
        nativeOutput = output
        refresh()
    }

    private var registered = false
    private var streamDevicesReceiverRegistered = false
    @Volatile private var musicStreamDeviceTypes: List<Int> = emptyList()
    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refresh()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refresh()
    }

    /** 设备不增减时的路由切换（如插入有线设备后蓝牙让出媒体）只体现在媒体流设备变化广播里 */
    private val streamDevicesReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, -1) != AudioManager.STREAM_MUSIC) return
            musicStreamDeviceTypes = audioOutputTypesForStreamDevices(intent.getIntExtra(EXTRA_VOLUME_STREAM_DEVICES, 0))
            refreshPlaybackRoute(initial = false)
        }
    }

    fun start(onPlaybackRoute: ((Boolean) -> Unit)? = null) {
        stopped = false
        playbackRouteListener = onPlaybackRoute
        val manager = audioManager ?: return
        if (!registered) {
            runCatching { manager.registerAudioDeviceCallback(callback, mainHandler) }
                .onSuccess { registered = true }
                .onFailure { NPLogger.w("NERI-AudioEffects", "register route callback failed", it) }
        }
        registerStreamDevicesReceiver()
        refresh()
    }

    fun stop() {
        stopped = true
        playbackRouteListener = null
        firstTrack = true
        // 音轨可能正在被 Media3 释放，这里只放手，监听由播放线程在释放前移除
        track = null
        val manager = audioManager ?: return
        if (registered) runCatching { manager.unregisterAudioDeviceCallback(callback) }
        registered = false
        if (streamDevicesReceiverRegistered) runCatching { appContext.unregisterReceiver(streamDevicesReceiver) }
        streamDevicesReceiverRegistered = false
    }

    fun refresh() {
        if (stopped) return
        onRouteChanged(nativeOutput ?: systemOutput())
    }

    class MediaRoute(val devices: List<AudioDeviceInfo>, val inferredFromTypes: Boolean)

    /** 每次确认都重读音轨，null 表示没有路由报告，空列表表示报告的设备均无法识别 */
    fun mediaRoute(): MediaRoute? {
        if (stopped || nativeOutput != null) return null
        reportedOutputs()?.let { return MediaRoute(it, inferredFromTypes = false) }
        if (musicStreamDeviceTypes.isEmpty()) return null
        val candidates = runCatching {
            audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
                .filter { it.mediaDeviceType in musicStreamDeviceTypes }
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        return MediaRoute(candidates, inferredFromTypes = true)
    }

    private fun reportedOutputs(): List<AudioDeviceInfo>? {
        val actual = runCatching {
            if (Build.VERSION.SDK_INT >= 36) track?.routedDevices.orEmpty()
            else listOfNotNull(track?.routedDevice)
        }.getOrDefault(emptyList())
        return actual.ifEmpty { mediaPolicyOutputs() }
            .takeIf { it.isNotEmpty() }
            ?.filter { it.mediaDeviceType != AudioDeviceInfo.TYPE_UNKNOWN }
    }

    private fun mediaPolicyOutputs(): List<AudioDeviceInfo> {
        val manager = audioManager ?: return emptyList()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return emptyList()
        return runCatching { manager.getAudioDevicesForAttributes(mediaAttributes).orEmpty() }
            .getOrDefault(emptyList())
    }

    private fun systemOutput(): AudioEffectsOutput {
        reportedOutputs()?.let { return describeRoutedOutputs(it) }
        val manager = audioManager ?: return AudioEffectsOutput(AudioOutputRoute.SPEAKER)
        val connected = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).asList() }
            .getOrDefault(emptyList())
        val types = connected.map { it.mediaDeviceType }
        val routedTypes = musicStreamDeviceTypes.filter { it in types }
        val candidates = connected.filter { it.mediaDeviceType in routedTypes }
        if (candidates.size == 1) return describeRoutedOutputs(candidates)
        return AudioEffectsOutput(inferRoute(routedTypes, types))
    }

    private var lastInferredEvidence: String? = null

    private fun inferRoute(routedTypes: List<Int>, connectedTypes: List<Int>): AudioOutputRoute {
        val route = resolveAudioOutputRoute(routedTypes, connectedTypes)
        // 厂商的常驻输出设备无法在开发机复现，推断依据变化时记一笔，方便从用户日志确认。
        val evidence = "route=$route connected=$connectedTypes stream=$musicStreamDeviceTypes"
        if (evidence != lastInferredEvidence) {
            lastInferredEvidence = evidence
            NPLogger.d("NERI-AudioEffects", "inferred output $evidence")
        }
        return route
    }

    private fun registerStreamDevicesReceiver() {
        if (streamDevicesReceiverRegistered) return
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                streamDevicesReceiver,
                IntentFilter(ACTION_STREAM_DEVICES_CHANGED),
                null,
                mainHandler,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }.onSuccess { streamDevicesReceiverRegistered = true }
            .onFailure { NPLogger.w("NERI-AudioEffects", "register stream devices receiver failed", it) }
    }

    private val mediaAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    }

    private fun describeRoutedOutputs(devices: List<AudioDeviceInfo>): AudioEffectsOutput {
        val route = resolveAudioOutputRoute(devices.map { it.mediaDeviceType }, emptyList())
        val device = devices.singleOrNull() ?: return AudioEffectsOutput(route)
        return AudioEffectsOutput.fromProductName(route, device.outputProductName(route))
    }
}
