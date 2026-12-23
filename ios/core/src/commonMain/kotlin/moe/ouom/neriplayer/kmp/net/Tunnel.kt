package moe.ouom.neriplayer.kmp.net

/** 是否开着 VPN。代理软件只在这时把公网域名解析成私有网段的地址 */
internal expect fun isTunnelled(): Boolean
