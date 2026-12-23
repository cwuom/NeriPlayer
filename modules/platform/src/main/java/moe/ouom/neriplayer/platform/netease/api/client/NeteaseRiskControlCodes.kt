package moe.ouom.neriplayer.platform.netease.api.client

// 官方客户端 u42.a.B1() 按风控处理的业务码
internal val NETEASE_RISK_CONTROL_CODES = setOf(-462, -461, -460, -449, -448, -447, -446, -445, -444)

fun isNeteaseRiskControlCode(code: Int): Boolean = code in NETEASE_RISK_CONTROL_CODES
