package moe.ouom.neriplayer.mod.sandbox

import java.io.IOException

/** 桌面 JVM 只用来编译和跑测试，没有带脚本引擎 */
internal fun platformConnector(): SandboxConnector = SandboxConnector { throw IOException("the script engine is not available") }
