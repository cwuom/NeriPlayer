package moe.ouom.neriplayer.mod.sandbox

/** 一条到隔离进程的连接。测试用同进程实现替换，其余逻辑不变 */
internal interface Sandbox {
    fun start(modId: String, boot: IsolateBoot, inbox: IsolateOutbox)
    fun deliver(modId: String, type: String, payload: String?)
    fun stop(modId: String)

    /** 断开后系统会回收整个隔离进程 */
    fun close()
}

internal fun interface SandboxConnector {
    suspend fun connect(onDied: () -> Unit): Sandbox
}
