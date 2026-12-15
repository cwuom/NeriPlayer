package moe.ouom.neriplayer.core.player.usb.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState

internal fun UsbExclusiveNativeState.isOpenPlayerPcm(handle: Long): Boolean =
    this.handle == handle && source == "player_pcm" && opened

/**
 * PCM 写线程不持有 sessionLock，它读到的快照可能已经被停止、重开或重配覆盖
 * 只在最新状态仍是同一个打开句柄时合并统计，已关闭的会话不能被写回成打开
 */
internal fun MutableStateFlow<UsbExclusiveNativeState>.publishPlayerPcmProgress(
    handle: Long,
    transform: (UsbExclusiveNativeState) -> UsbExclusiveNativeState
) = update { latest -> if (latest.isOpenPlayerPcm(handle)) transform(latest) else latest }
