@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine.datasource

import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSpec
import moe.ouom.neriplayer.common.logging.NPLogger

private const val TAG = "NERI-PlayerCache"

internal class SpaceAwareCacheDataSink(
    private val delegate: DataSink,
    private val canWrite: () -> Boolean
) : DataSink {
    private var delegateNeedsClosing = false

    override fun open(dataSpec: DataSpec) {
        close()
        if (!canWrite()) {
            NPLogger.d(TAG, "audio is not cached: cache limit is unset or storage is low, position=${dataSpec.position}")
            return
        }
        // open 失败也可能留下部分文件，保留后续 close 的清理责任
        delegateNeedsClosing = true
        delegate.open(dataSpec)
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (!delegateNeedsClosing) return
        if (!canWrite()) {
            NPLogger.w(TAG, "stop caching current audio: storage is low or cache was disabled")
            close()
            return
        }
        delegate.write(buffer, offset, length)
    }

    override fun close() {
        if (!delegateNeedsClosing) return
        delegateNeedsClosing = false
        delegate.close()
    }

    class Factory(
        private val delegateFactory: DataSink.Factory,
        private val canWrite: () -> Boolean
    ) : DataSink.Factory {
        override fun createDataSink(): DataSink = SpaceAwareCacheDataSink(delegateFactory.createDataSink(), canWrite)
    }
}
