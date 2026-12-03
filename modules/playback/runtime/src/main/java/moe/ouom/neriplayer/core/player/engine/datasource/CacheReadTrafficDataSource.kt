@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine.datasource

import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import moe.ouom.neriplayer.data.traffic.TrafficByteAccumulator
import moe.ouom.neriplayer.data.traffic.TrafficStatsRepository

internal class CacheReadTrafficDataSource(
    private val delegate: DataSource,
    private val onCachedBytesRead: (Long) -> Unit
) : DataSource by delegate {
    private val trafficLock = Any()
    private var accumulator: TrafficByteAccumulator? = null
    private var active = false

    override fun open(dataSpec: DataSpec): Long {
        val nextAccumulator = TrafficByteAccumulator(onFlush = onCachedBytesRead)
        synchronized(trafficLock) {
            active = false
            accumulator?.flush()
            accumulator = nextAccumulator
        }
        val length = try {
            delegate.open(dataSpec)
        } catch (error: Exception) {
            synchronized(trafficLock) {
                if (accumulator === nextAccumulator) {
                    accumulator = null
                    active = false
                }
                nextAccumulator.flush()
            }
            throw error
        }
        synchronized(trafficLock) {
            if (accumulator === nextAccumulator) active = true
        }
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val readAccumulator = synchronized(trafficLock) {
            accumulator.takeIf { active }
        }
        val read = delegate.read(buffer, offset, length)
        if (read > 0 && readAccumulator != null) {
            synchronized(trafficLock) {
                readAccumulator.add(read.toLong())
                // 关闭或重开期间返回的读取仍属于原会话，尾数不能留在已关闭的累加器里
                if (!active || accumulator !== readAccumulator) readAccumulator.flush()
            }
        }
        return read
    }

    override fun close() {
        val closingAccumulator = synchronized(trafficLock) {
            active = false
            accumulator.also { accumulator = null }
        }
        try {
            delegate.close()
        } finally {
            synchronized(trafficLock) {
                closingAccumulator?.flush()
            }
        }
    }

    class Factory(
        private val trafficStatsRepository: TrafficStatsRepository
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = CacheReadTrafficDataSource(
            delegate = FileDataSource.Factory().createDataSource(),
            onCachedBytesRead = trafficStatsRepository::recordCacheHitBytes
        )
    }
}
