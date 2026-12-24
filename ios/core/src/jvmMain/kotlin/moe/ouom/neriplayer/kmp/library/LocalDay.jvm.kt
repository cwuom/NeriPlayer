package moe.ouom.neriplayer.kmp.library

import java.util.TimeZone

internal actual fun utcOffsetSeconds(epochMs: Long): Int = TimeZone.getDefault().getOffset(epochMs) / 1000
