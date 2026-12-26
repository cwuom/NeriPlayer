package moe.ouom.neriplayer.core.download.manager.state

/** 启动时没做成的残留下载收尾，只对当时的下载目录和准入票据有效 */
internal data class PostponedArtifactRecovery(
    val rootKey: String,
    val admissionTicket: Long
)

/** 启动扫描没按时发布时把收尾记在这里，等后来发布的扫描补做，每次启动最多一次 */
internal class PostponedArtifactRecoverySlot {
    private var postponed: PostponedArtifactRecovery? = null
    private var closed = false

    @Synchronized
    fun postpone(recovery: PostponedArtifactRecovery) {
        if (!closed) postponed = recovery
    }

    @Synchronized
    fun current(): PostponedArtifactRecovery? = postponed

    /** 真正开始做的那一刻才用掉机会，只是排上队却没做成的不算 */
    @Synchronized
    fun claim(recovery: PostponedArtifactRecovery): Boolean = (postponed == recovery).also { if (it) close() }

    @Synchronized
    fun close() {
        postponed = null
        closed = true
    }
}
