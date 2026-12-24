package moe.ouom.neriplayer.core.player.audio.output

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import java.util.concurrent.ConcurrentHashMap
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.policy.usb.UsbExclusiveBackgroundAudioAnchorSpec
import moe.ouom.neriplayer.core.player.policy.usb.UsbExclusiveBackgroundAudioAnchorTransferMode
import moe.ouom.neriplayer.core.player.policy.usb.isUsbExclusiveAnchorRouteTheClaimedDevice
import moe.ouom.neriplayer.core.player.policy.usb.isUsbExclusiveBackgroundAudioAnchorBuiltInRoute
import moe.ouom.neriplayer.core.player.policy.usb.isUsbExclusiveBackgroundAudioAnchorUsbRoute
import moe.ouom.neriplayer.core.player.policy.usb.shouldWriteUsbExclusiveBackgroundAudioAnchorCarrier
import moe.ouom.neriplayer.core.player.policy.usb.usbExclusiveBackgroundAudioAnchorCarrier
import moe.ouom.neriplayer.core.player.policy.usb.usbExclusiveBackgroundAudioAnchorSpecs

// 跟随系统默认输出，指定扬声器会使部分设备的媒体音量键失去对 USB 输出的控制
internal class BackgroundAudioAnchor(private val writerName: String) {
    internal companion object {
        private const val TAG = "NERI-BackgroundAudioAnchor"
        private const val BYTES_PER_SAMPLE = 2
        private const val STREAM_BUFFER_MULTIPLIER = 2
        private const val MAX_EMPTY_WRITES = 6
        private const val FIRST_RETRY_MS = 10L
        private const val MAX_RETRY_MS = 100L
        private val playingAnchors: MutableSet<BackgroundAudioAnchor> = ConcurrentHashMap.newKeySet()

        /** 正在播放的保活静音数，它们和真正的音乐一样出现在系统的播放列表里 */
        val playingCount: Int get() = playingAnchors.size
    }

    // 每次服务心跳更新快照，只有真正路由到 USB 时才在写入线程检查输出列表
    private class UsbClaim(context: Context, val isClaimed: () -> Boolean) {
        val onlyOutputId by lazy {
            runCatching {
                val manager = context.applicationContext.getSystemService(AudioManager::class.java)
                val outputs = manager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
                    .filter { isUsbExclusiveBackgroundAudioAnchorUsbRoute(it.type) }
                if (isUsbExclusiveAnchorRouteTheClaimedDevice(outputs.size)) outputs.single().id else null
            }.getOrNull()
        }
    }

    private class ActiveAnchor(
        val track: AudioTrack,
        val spec: UsbExclusiveBackgroundAudioAnchorSpec,
        val silence: ByteArray,
        val carrier: ByteArray,
    ) {
        @Volatile
        var carrierActive = false

        @Volatile
        var routedOutputId: Int? = null

        @Volatile
        var routedOutputType: Int? = null

        @Volatile
        var usbClaim: UsbClaim? = null

        @Volatile
        var running = true

        var streamWriter: Thread? = null
    }

    private val lock = Any()
    private var activeAnchor: ActiveAnchor? = null

    fun start(context: Context, reason: String, usbStreamClaimed: (() -> Boolean)? = null): Boolean {
        synchronized(lock) {
            val anchor = activeAnchor?.takeIf { initialized(it.track) } ?: run {
                releaseLocked("replace_unusable:$reason")
                createAnchor(reason)?.also { activeAnchor = it } ?: return false
            }
            anchor.usbClaim = usbStreamClaimed?.let { UsbClaim(context, it) }
            return resume(anchor, reason)
        }
    }

    fun stop(reason: String) {
        synchronized(lock) {
            releaseLocked(reason)
        }
    }

    private fun initialized(track: AudioTrack): Boolean = runCatching {
        track.state == AudioTrack.STATE_INITIALIZED
    }.getOrDefault(false)

    fun diagnosticSummary(): String {
        return synchronized(lock) {
            val anchor = activeAnchor ?: return@synchronized "inactive"
            val playing = runCatching {
                initialized(anchor.track) && anchor.track.playState == AudioTrack.PLAYSTATE_PLAYING
            }.getOrDefault(false)
            "playing=$playing spec=${anchor.spec.name} carrier=${anchor.carrierActive} " +
                "route=${anchor.routedOutputId ?: "none"}/" +
                "${anchor.routedOutputType ?: "none"} " +
                "writer=${anchor.streamWriter?.isAlive == true}"
        }
    }

    private fun createAnchor(reason: String): ActiveAnchor? {
        for (spec in usbExclusiveBackgroundAudioAnchorSpecs()) {
            val anchor = createAnchor(reason, spec)
            if (anchor != null) return anchor
        }
        NPLogger.w(TAG, "no compatible background media anchor reason=$reason")
        return null
    }

    private fun createAnchor(
        reason: String,
        spec: UsbExclusiveBackgroundAudioAnchorSpec,
    ): ActiveAnchor? {
        val channelMask = when (spec.channelCount) {
            1 -> AudioFormat.CHANNEL_OUT_MONO
            2 -> AudioFormat.CHANNEL_OUT_STEREO
            else -> return null
        }
        val payloadBytes = spec.bufferFrames * spec.channelCount * BYTES_PER_SAMPLE
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(spec.sampleRateHz)
                        .setChannelMask(channelMask)
                        .build()
                )
                .setTransferMode(platformTransferMode(spec.transferMode))
                .setBufferSizeInBytes(resolveBufferBytes(spec, channelMask, payloadBytes))
                .build()
        }.onFailure { error ->
            NPLogger.w(TAG, "create failed reason=$reason spec=${spec.name}", error)
        }.getOrNull() ?: return null

        if (!initialized(track)) {
            NPLogger.w(TAG, "create returned uninitialized track reason=$reason spec=${spec.name}")
            releaseTrack(track)
            return null
        }
        val silence = ByteArray(payloadBytes)
        val carrier = usbExclusiveBackgroundAudioAnchorCarrier(
            bufferBytes = payloadBytes,
            channelCount = spec.channelCount
        )
        val initialized = initializeTrack(track, spec, silence)
        if (!initialized) {
            NPLogger.w(TAG, "initialize rejected reason=$reason spec=${spec.name}")
            releaseTrack(track)
            return null
        }
        return ActiveAnchor(
            track = track,
            spec = spec,
            silence = silence,
            carrier = carrier,
        )
    }

    private fun resolveBufferBytes(
        spec: UsbExclusiveBackgroundAudioAnchorSpec,
        channelMask: Int,
        requestedBytes: Int
    ): Int {
        if (spec.transferMode == UsbExclusiveBackgroundAudioAnchorTransferMode.StaticLoop) {
            return requestedBytes
        }
        val minBufferBytes = runCatching {
            AudioTrack.getMinBufferSize(spec.sampleRateHz, channelMask, AudioFormat.ENCODING_PCM_16BIT)
        }.getOrDefault(0).coerceAtLeast(0)
        // 拒绝超过一秒的最小缓冲区，避免异常设备值导致溢出或大额分配
        require(minBufferBytes <= spec.sampleRateHz * spec.channelCount * BYTES_PER_SAMPLE)
        return maxOf(requestedBytes, minBufferBytes * STREAM_BUFFER_MULTIPLIER)
    }

    private fun platformTransferMode(
        transferMode: UsbExclusiveBackgroundAudioAnchorTransferMode
    ): Int {
        return when (transferMode) {
            UsbExclusiveBackgroundAudioAnchorTransferMode.StaticLoop -> AudioTrack.MODE_STATIC
            UsbExclusiveBackgroundAudioAnchorTransferMode.Streaming -> AudioTrack.MODE_STREAM
        }
    }

    private fun initializeTrack(
        track: AudioTrack,
        spec: UsbExclusiveBackgroundAudioAnchorSpec,
        payload: ByteArray
    ): Boolean {
        return runCatching {
            when (spec.transferMode) {
                UsbExclusiveBackgroundAudioAnchorTransferMode.StaticLoop -> {
                    val written = track.write(payload, 0, payload.size)
                    if (written != payload.size) return@runCatching false
                    val loopFrames = track.bufferSizeInFrames.coerceAtLeast(0)
                    loopFrames > 0 && track.setLoopPoints(0, loopFrames, -1) == AudioTrack.SUCCESS
                }

                UsbExclusiveBackgroundAudioAnchorTransferMode.Streaming -> true
            }
        }.onFailure { error ->
            NPLogger.w(TAG, "initialize failed spec=${spec.name}", error)
        }.getOrDefault(false)
    }

    private fun resume(anchor: ActiveAnchor, reason: String): Boolean {
        val track = anchor.track
        val playing = runCatching {
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) return@runCatching false
            if (anchor.spec.transferMode == UsbExclusiveBackgroundAudioAnchorTransferMode.Streaming &&
                anchor.streamWriter == null
            ) {
                val thread = Thread({ stream(anchor) }, writerName)
                thread.isDaemon = true
                anchor.streamWriter = thread
                thread.start()
            }
            true
        }.onFailure { error ->
            NPLogger.w(TAG, "play failed reason=$reason", error)
        }.getOrDefault(false)
        if (playing) playingAnchors += this else releaseLocked("play_failed:$reason")
        return playing
    }

    private fun stream(anchor: ActiveAnchor) {
        try {
            writeWhileActive(anchor)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            if (anchor.running) NPLogger.w(TAG, "stream write failed spec=${anchor.spec.name}", error)
        } finally {
            synchronized(lock) {
                if (activeAnchor === anchor) releaseLocked("writer_stopped")
            }
        }
    }

    private fun writeWhileActive(anchor: ActiveAnchor) {
        var offset = 0
        var emptyWrites = 0
        var retryMs = FIRST_RETRY_MS
        while (anchor.running) {
            val payload = resolveStreamingPayload(anchor)
            val remaining = payload.size - offset
            if (!anchor.running) return
            val written = anchor.track.write(payload, offset, remaining, AudioTrack.WRITE_BLOCKING)
            when {
                written !in 0..remaining -> return
                written == 0 -> {
                    // 某些驱动在切换路由时连续返回零，留给下一次健康检查重建
                    if (++emptyWrites >= MAX_EMPTY_WRITES) return
                    Thread.sleep(retryMs)
                    retryMs = minOf(retryMs * 2, MAX_RETRY_MS)
                }
                else -> {
                    emptyWrites = 0
                    retryMs = FIRST_RETRY_MS
                    offset = if (written == remaining) 0 else offset + written
                }
            }
        }
    }

    private fun routedDevice(track: AudioTrack): AudioDeviceInfo? =
        if (Build.VERSION.SDK_INT >= 36) track.routedDevices.singleOrNull() else track.routedDevice

    private fun resolveStreamingPayload(anchor: ActiveAnchor): ByteArray {
        val route = runCatching {
            routedDevice(anchor.track)?.let { it.id to it.type }
        }.getOrNull()
        val routedOutputId = route?.first
        val routedOutputType = route?.second
        val routeChanged = anchor.routedOutputId != routedOutputId ||
            anchor.routedOutputType != routedOutputType
        val claim = anchor.usbClaim
        val carrierActive = shouldWriteUsbExclusiveBackgroundAudioAnchorCarrier(
            transferMode = anchor.spec.transferMode,
            routedToBuiltInOutput = isUsbExclusiveBackgroundAudioAnchorBuiltInRoute(routedOutputType),
            routedToClaimedUsbOutput = claim != null && routedOutputId != null && routedOutputId > 0 &&
                isUsbExclusiveBackgroundAudioAnchorUsbRoute(routedOutputType) &&
                claim.onlyOutputId == routedOutputId && runCatching { claim.isClaimed() }.getOrDefault(false),
        )
        val carrierChanged = anchor.carrierActive != carrierActive
        anchor.routedOutputId = routedOutputId
        anchor.routedOutputType = routedOutputType
        anchor.carrierActive = carrierActive
        if (routeChanged || carrierChanged) {
            NPLogger.i(
                TAG,
                "background media anchor route spec=${anchor.spec.name} " +
                    "route=${routedOutputId ?: "none"}/${routedOutputType ?: "none"} " +
                    "carrier=$carrierActive"
            )
        }
        return if (carrierActive) anchor.carrier else anchor.silence
    }

    private fun releaseLocked(reason: String) {
        val anchor = activeAnchor ?: return
        activeAnchor = null
        playingAnchors -= this
        anchor.running = false
        anchor.streamWriter?.takeUnless { it === Thread.currentThread() }?.interrupt()
        releaseTrack(anchor.track)
        NPLogger.i(
            TAG,
            "released background media anchor reason=$reason spec=${anchor.spec.name} " +
                "carrier=${anchor.carrierActive}"
        )
    }

    private fun releaseTrack(track: AudioTrack) {
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.release() }.onFailure { error ->
            NPLogger.w(TAG, "release failed", error)
        }
    }
}
