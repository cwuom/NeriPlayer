@file:Suppress("PackageDirectoryMismatch", "UnusedReceiverParameter")
@file:OptIn(NativeRuntimeApi::class, ExperimentalStdlibApi::class)

package moe.ouom.neriplayer.mod.trace

import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import moe.ouom.neriplayer.kmp.jdk.Runtime
import moe.ouom.neriplayer.kmp.jdk.System

/** 只给 TraceCostTest 量内存用，量的是上一次回收以后还留着的对象 */
internal fun System.gc() = GC.collect()

internal fun Runtime.totalMemory(): Long = GC.lastGCInfo?.memoryUsageAfter.orEmpty().values.sumOf { it.totalObjectsSizeBytes }

internal fun Runtime.freeMemory(): Long = 0L
