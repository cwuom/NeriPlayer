package moe.ouom.neriplayer.core.player.assets

/** Stands in for WorkManager and remembers what it was asked to do. */
internal class RecordingDownloadWork : ModelDownloadWork {
    val started = mutableListOf<ModelDownloadRequest>()
    var dropped = 0

    override fun start(model: ModelDownload, request: ModelDownloadRequest) {
        started += request
    }

    override fun cancel(model: ModelDownload) {
        dropped++
    }
}
