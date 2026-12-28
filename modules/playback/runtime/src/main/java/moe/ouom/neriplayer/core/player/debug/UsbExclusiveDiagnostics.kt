package moe.ouom.neriplayer.core.player.debug

import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveDiagnosticsSnapshot
import moe.ouom.neriplayer.data.model.playback.usb.UsbAudioOutputDebugInfo
import moe.ouom.neriplayer.data.model.playback.usb.UsbHostDeviceDebugInfo
import moe.ouom.neriplayer.data.model.playback.usb.UsbInterfaceDebugInfo

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import moe.ouom.neriplayer.core.player.service.AudioPlayerService
import moe.ouom.neriplayer.core.player.usb.PlayerManagerUsbExclusiveHostPort
import moe.ouom.neriplayer.core.player.usb.UsbExclusivePlayerHost
import moe.ouom.neriplayer.core.player.audio.isUsbOutputType
import moe.ouom.neriplayer.core.player.usb.session.UsbExclusiveSessionController
import moe.ouom.neriplayer.core.player.usb.path.UsbExclusiveAudioPathTracker
import moe.ouom.neriplayer.core.player.usb.session.UsbExclusiveWakeLock
import moe.ouom.neriplayer.core.player.usb.device.UsbHostLabel
import moe.ouom.neriplayer.core.player.usb.device.UsbOutputHost
import moe.ouom.neriplayer.core.player.usb.device.UsbSystemAudioOutput
import moe.ouom.neriplayer.core.player.usb.device.audioServiceOrNull
import moe.ouom.neriplayer.core.player.usb.device.hasAmbiguousUnnamedUsbHost
import moe.ouom.neriplayer.core.player.usb.device.matchesSelectedUsbHostKey
import moe.ouom.neriplayer.core.player.usb.device.readUsbDeviceInfo
import moe.ouom.neriplayer.core.player.usb.device.selectSystemUsbOutput
import moe.ouom.neriplayer.core.player.usb.device.usbServiceOrNull
import moe.ouom.neriplayer.core.player.usb.device.usbExclusiveDeviceKey
import moe.ouom.neriplayer.core.player.usb.device.isSystemUsbAudioRoutingAbsent
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_DEVICE_KEY
import moe.ouom.neriplayer.data.settings.playback.readPlaybackPreferenceSnapshotSync
import moe.ouom.neriplayer.data.settings.usb.toUsbExclusivePreferences
import moe.ouom.neriplayer.common.logging.NPLogger

object UsbExclusiveDiagnostics {
    private const val TAG = "NERI-UsbExclusive"
    private const val USB_SUBCLASS_AUDIO_STREAMING = 0x02
    private val host: UsbExclusivePlayerHost = PlayerManagerUsbExclusiveHostPort
    private val permissions = UsbPermissionRequests(
        selectedKey = { context ->
            if (host.isPlayerInitialized()) host.usbExclusivePreferences.selectedDeviceKey
            else readPlaybackPreferenceSnapshotSync(context).toUsbExclusivePreferences().selectedDeviceKey
        },
        onGranted = { host.retryUsbExclusivePlayback("usb_permission_granted") }
    )

    fun snapshot(context: Context): UsbExclusiveDiagnosticsSnapshot {
        val appContext = context.applicationContext ?: context
        val settings = readPlaybackPreferenceSnapshotSync(appContext)
        val audioScan = queryAudioOutputs(appContext)
        val hostScan = queryUsbHostDevices(appContext)
        val currentDevice = host.currentAudioDeviceFlow.value
        val nativeState = UsbExclusiveSessionController.state.value
        val pathState = UsbExclusiveAudioPathTracker.state.value
        val usbPreferences = if (host.isPlayerInitialized()) {
            host.usbExclusivePreferences
        } else {
            settings.toUsbExclusivePreferences()
        }
        val usbExclusiveEnabled = if (host.isPlayerInitialized()) {
            host.usbExclusivePlaybackEnabled
        } else {
            settings.usbExclusivePlayback
        }
        val allowMixedPlayback = if (host.isPlayerInitialized()) {
            host.allowMixedPlaybackEnabled
        } else {
            settings.allowMixedPlayback
        }
        val selectedDeviceKey = usbPreferences.selectedDeviceKey
        val selectedUsbHostDevice = selectHost(hostScan, selectedDeviceKey)
        val selectedUsbOutput = selectedUsbHostDevice?.let { device ->
            val hosts = hostScan.devices.filter { it.hasAudioStreamingInterface }
                .map { UsbHostLabel(it.deviceKey, it.productName) }
            selectOutput(audioScan, selectedDeviceKey, UsbOutputHost(device.deviceKey, hosts))
        }
        val systemUsbAudioRoutingAbsent = selectedUsbHostDevice?.hasPermission == true && audioScan.complete &&
            audioScan.devices.none { it.isUsbOutput } &&
            isSystemUsbAudioRoutingAbsent(appContext, selectedDeviceKey)
        val systemRouteSummary = usbExclusiveSystemRouteSummary(
            usbExclusiveEnabled = usbExclusiveEnabled,
            selectedUsbOutputAvailable = selectedUsbOutput != null,
            systemUsbAudioRoutingAbsent = systemUsbAudioRoutingAbsent
        )
        val liveOpenGateReason = UsbExclusiveSessionController.playerPcmOpenGateReason()
        val nativeExclusiveSummary = when {
            nativeState.streaming -> "NATIVE_EXCLUSIVE_STREAMING"
            nativeState.opened -> "NATIVE_EXCLUSIVE_OPENED"
            nativeState.available -> "NATIVE_EXCLUSIVE_IDLE"
            else -> "NATIVE_EXCLUSIVE_UNAVAILABLE"
        }

        return UsbExclusiveDiagnosticsSnapshot(
            usbExclusivePlaybackEnabled = usbExclusiveEnabled,
            allowMixedPlaybackEnabled = allowMixedPlayback,
            selectedDeviceKey = selectedDeviceKey,
            sampleRateMode = usbPreferences.sampleRateMode.storageValue,
            bitDepthMode = usbPreferences.bitDepthMode.storageValue,
            bufferProfile = usbPreferences.bufferProfile.storageValue,
            unsupportedFormatPolicy = usbPreferences.unsupportedFormatPolicy.storageValue,
            sampleRateCompatibility = usbPreferences.sampleRateCompatibilityEnabled,
            bitDepthCompatibility = usbPreferences.bitDepthCompatibilityEnabled,
            channelCompatibility = usbPreferences.channelCompatibilityEnabled,
            foregroundBufferMs = usbPreferences.foregroundBufferMs,
            backgroundBufferMs = usbPreferences.backgroundBufferMs,
            playerInitialized = host.isPlayerInitialized(),
            playerPlaying = host.isPlayingFlow.value,
            currentPlayerDeviceName = currentDevice?.name,
            currentPlayerDeviceType = currentDevice?.type,
            audioOutputs = audioScan.devices,
            usbHostDevices = hostScan.devices,
            usbHostScanComplete = hostScan.complete,
            selectedUsbOutput = selectedUsbOutput,
            selectedUsbHostDevice = selectedUsbHostDevice,
            lastPermissionEvent = permissions.lastEvent,
            systemRouteSummary = systemRouteSummary,
            systemRouteLimitation = "system route only; this does not prove mixer bypass",
            nativeExclusiveSummary = nativeExclusiveSummary,
            nativeExclusiveSource = nativeState.source,
            nativeExclusiveRuntime = nativeState.runtimeReport,
            nativeExclusiveStreaming = nativeState.streaming,
            nativeExclusiveError = nativeState.lastError,
            audioServiceInstanceActive = AudioPlayerService.isInstanceActiveForDiagnostics(),
            audioServiceForegroundActive = AudioPlayerService.isForegroundActiveForDiagnostics(),
            usbWakeLockHeld = UsbExclusiveWakeLock.isHeld(),
            nativePcmLevelBytes = nativeState.pcmLevelBytes,
            nativePcmCapacityBytes = nativeState.pcmCapacityBytes,
            nativePcmFreeBytes = nativeState.pcmFreeBytes,
            nativePcmBackpressureEvents = nativeState.pcmBackpressureEvents,
            nativePcmBackpressureCurrentMs = nativeState.pcmBackpressureCurrentMs,
            nativePcmBackpressureMaxMs = nativeState.pcmBackpressureMaxMs,
            nativePlayerSignalFrames = nativeState.playerSignalFrames,
            nativePlayerSilentFrames = nativeState.playerSilentFrames,
            nativePlayerSignalBytes = nativeState.playerSignalBytes,
            nativeOutputPeak = nativeState.outputPeak,
            nativeLastOutputPeak = nativeState.lastOutputPeak,
            nativeChannel0OutputPeak = nativeState.channel0OutputPeak,
            nativeChannel1OutputPeak = nativeState.channel1OutputPeak,
            nativeLastChannel0OutputPeak = nativeState.lastChannel0OutputPeak,
            nativeLastChannel1OutputPeak = nativeState.lastChannel1OutputPeak,
            requestedPath = pathState.requestedPath,
            effectivePath = pathState.effectivePath,
            fallbackReason = pathState.fallbackReason,
            sinkPlaying = pathState.sinkPlaying,
            nativePaused = pathState.nativePaused,
            inputFormat = pathState.inputFormat,
            requestedOutputFormat = nativeState.requestedOutputFormat,
            requestedPlaybackParameters = pathState.requestedPlaybackParameters,
            requestedVolume = pathState.requestedVolume,
            hardwareVolumeStatus = pathState.hardwareVolumeStatus,
            systemUsbAudioRoutingAbsent = systemUsbAudioRoutingAbsent,
            nativeOpenGateReason = liveOpenGateReason,
            nativeOpenFailureCause = listOf(pathState.fallbackReason, nativeState.lastError, liveOpenGateReason)
                .firstNotNullOfOrNull(::usbExclusiveOpenFailure)
        )
    }

    fun ensureUsbPermissionIfNeeded(context: Context, reason: String): Boolean = permissions.ensure(context, reason)

    fun logSnapshot(context: Context, reason: String) {
        val snapshot = snapshot(context)
        NPLogger.d(
            TAG,
            "diagnostics($reason): system=${snapshot.systemRouteSummary}, native=${snapshot.nativeExclusiveSummary}, " +
                "outputs=${snapshot.audioOutputs.size}, hosts=${snapshot.usbHostDevices.size}, " +
                "permission=${snapshot.hasUsbPermission}"
        )
    }

    private data class DeviceScan<T>(val devices: List<T> = emptyList(), val complete: Boolean = false)

    private fun <T, R> scan(devices: List<T>, describe: (T) -> R): DeviceScan<R> {
        val readable = devices.mapNotNull { device -> readUsbDeviceInfo { describe(device) } }
        return DeviceScan(readable, readable.size == devices.size)
    }

    private fun queryUsbHostDevices(context: Context): DeviceScan<UsbHostDeviceDebugInfo> {
        val manager = context.usbServiceOrNull() ?: return DeviceScan()
        val devices = readUsbDeviceInfo { manager.deviceList.values.toList() } ?: return DeviceScan()
        val result = scan(devices) { it.toDebugInfo(manager) }
        return result.copy(devices = result.devices.sortedBy { it.deviceName })
    }

    private fun queryAudioOutputs(context: Context): DeviceScan<UsbAudioOutputDebugInfo> {
        val manager = context.audioServiceOrNull() ?: return DeviceScan()
        val devices = readUsbDeviceInfo { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }
            ?: return DeviceScan()
        return scan(devices) { it.toDebugInfo() }
    }

    private fun selectHost(scan: DeviceScan<UsbHostDeviceDebugInfo>, key: String): UsbHostDeviceDebugInfo? {
        if (!scan.complete) return null
        val hosts = scan.devices.filter { it.hasAudioStreamingInterface }
        if (hosts.hasAmbiguousUnnamedUsbHost(key, { it.vendorId }, { it.productId })) return null
        val candidates = hosts.filter {
            key == DEFAULT_USB_EXCLUSIVE_DEVICE_KEY || matchesSelectedUsbHostKey(it.deviceKey, key)
        }
        return selectUsbPermissionTarget(candidates) { it.hasPermission }
    }

    private fun selectOutput(
        scan: DeviceScan<UsbAudioOutputDebugInfo>,
        key: String,
        host: UsbOutputHost
    ): UsbAudioOutputDebugInfo? {
        if (!scan.complete) return null
        val candidates = scan.devices.filter { it.isUsbOutput && it.isSink }.map {
            UsbSystemAudioOutput(it.id, it.type, it.productName, it.address, it)
        }
        return selectSystemUsbOutput(candidates, key, host).device
    }

    private fun AudioDeviceInfo.toDebugInfo(): UsbAudioOutputDebugInfo {
        val usb = isUsbOutputType(type)
        return UsbAudioOutputDebugInfo(
            id = id,
            type = type,
            typeName = audioDeviceTypeName(type),
            productName = if (usb) productName?.toString().orEmpty() else "",
            address = if (usb) address.orEmpty() else "",
            isSink = isSink,
            isSource = isSource,
            sampleRates = sampleRates.toList(),
            channelCounts = channelCounts.toList(),
            encodings = encodings.toList(),
            isUsbOutput = usb
        )
    }

    private fun UsbDevice.toDebugInfo(usbManager: UsbManager): UsbHostDeviceDebugInfo {
        val interfaces = (0 until interfaceCount)
            .map { index -> getInterface(index).toDebugInfo() }
        val product = productName
        return UsbHostDeviceDebugInfo(
            deviceKey = usbExclusiveDeviceKey(product),
            deviceName = deviceName,
            productName = product ?: "unknown",
            manufacturerName = manufacturerName ?: "unknown",
            vendorId = vendorId,
            productId = productId,
            deviceClass = deviceClass,
            deviceClassName = usbClassName(deviceClass),
            deviceSubclass = deviceSubclass,
            deviceProtocol = deviceProtocol,
            interfaceCount = interfaceCount,
            hasAudioInterface = deviceClass == UsbConstants.USB_CLASS_AUDIO ||
                interfaces.any { it.interfaceClass == UsbConstants.USB_CLASS_AUDIO },
            hasAudioStreamingInterface = interfaces.any {
                it.interfaceClass == UsbConstants.USB_CLASS_AUDIO && it.interfaceSubclass == USB_SUBCLASS_AUDIO_STREAMING
            },
            hasPermission = usbManager.hasPermission(this),
            interfaces = interfaces
        )
    }

    private fun UsbInterface.toDebugInfo(): UsbInterfaceDebugInfo {
        return UsbInterfaceDebugInfo(
            id = id,
            interfaceClass = interfaceClass,
            interfaceClassName = usbClassName(interfaceClass),
            interfaceSubclass = interfaceSubclass,
            interfaceProtocol = interfaceProtocol,
            endpointCount = endpointCount
        )
    }

    private fun audioDeviceTypeName(type: Int): String {
        return when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "BUILTIN_SPEAKER"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED_HEADSET"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "WIRED_HEADPHONES"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BLUETOOTH_A2DP"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BLUETOOTH_SCO"
            AudioDeviceInfo.TYPE_USB_DEVICE -> "USB_DEVICE"
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB_ACCESSORY"
            AudioDeviceInfo.TYPE_USB_HEADSET -> "USB_HEADSET"
            AudioDeviceInfo.TYPE_HDMI -> "HDMI"
            AudioDeviceInfo.TYPE_LINE_ANALOG -> "LINE_ANALOG"
            AudioDeviceInfo.TYPE_LINE_DIGITAL -> "LINE_DIGITAL"
            AudioDeviceInfo.TYPE_DOCK -> "DOCK"
            AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "REMOTE_SUBMIX"
            else -> bleAudioDeviceTypeName(type) ?: "UNKNOWN"
        }
    }

    private fun bleAudioDeviceTypeName(type: Int): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return when (type) {
            AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE_HEADSET"
            AudioDeviceInfo.TYPE_BLE_SPEAKER -> "BLE_SPEAKER"
            AudioDeviceInfo.TYPE_BLE_BROADCAST -> "BLE_BROADCAST"
            else -> null
        }
    }

    private fun usbClassName(deviceClass: Int): String {
        return when (deviceClass) {
            UsbConstants.USB_CLASS_AUDIO -> "AUDIO"
            UsbConstants.USB_CLASS_COMM -> "COMM"
            UsbConstants.USB_CLASS_HID -> "HID"
            UsbConstants.USB_CLASS_HUB -> "HUB"
            UsbConstants.USB_CLASS_MASS_STORAGE -> "MASS_STORAGE"
            UsbConstants.USB_CLASS_PER_INTERFACE -> "PER_INTERFACE"
            UsbConstants.USB_CLASS_VENDOR_SPEC -> "VENDOR_SPEC"
            else -> "UNKNOWN"
        }
    }
}
