package moe.ouom.neriplayer.common.logging

/**
 * 日志文件会被用户直接发给别人排查问题，登录凭据在写盘前统一抹掉
 *
 * 这里是兜底，调用方仍不应主动记录 Cookie、Token 或密码。只替换值，保留键名，
 * 这样仍能看出某个凭据当时是否存在。
 */
object LogRedactor {
    private const val MASK = "<redacted>"

    private val sensitiveHeader = Regex(
        """(?i)\b((?:set-)?cookie|(?:proxy-)?authorization|x-goog-visitor-id)("?\s*[:=]\s*"?)([^"\r\n]+)"""
    )

    // 长度、布尔和空值不是凭据，保留它们才能判断「有没有带上」；必须整段匹配，Google 的令牌就以「1//」开头
    private val sensitiveValue = Regex(
        """(?i)(?<![A-Za-z0-9])(""" +
            """music_[ua]|_*csrf(?:_?token)?|sessdata|bili_jct|dedeuserid(?:__ckmd5)?|login_info|""" +
            """(?:__secure-)?(?:[13]p)?(?:sapisid|apisid|s?sid|hsid|psid(?:ts|cc)?)|""" +
            """(?:access|refresh|auth|id|session|device|visitor|po|api|github|personal)_?token|token|""" +
            """(?:access|api|auth|client|session)_?(?:key|secret)|(?:join|member|ws)?_?secret|""" +
            """password|passwd|passphrase|pwd|visitor_?data|unikey|(?:qrcode|oauth)_?key|captcha""" +
            """)("?\s*[=:]\s*"?)(?!(?:null|true|false|none|empty|missing|present|<redacted>|\d{1,4})(?:[\s"'&;,)\]}]|$))([^\s"'&;,)\]}]+)"""
    )

    private val bearerValue = Regex("""(?i)\b(bearer|basic|sapisidhash|sapisid[13]phash)\s+[A-Za-z0-9._~+/=-]{8,}""")
    private val githubToken = Regex("""\b(?:gh[pousr]_[A-Za-z0-9]{16,}|github_pat_[A-Za-z0-9_]{20,})""")
    private val urlUserInfo = Regex("""://[^/\s:@]+:[^/\s@]+@""")
    private val signedQuery = Regex(
        """(?i)([?&](?:l?sig|signature|upsig|auth_key|sign|w_rid|pot|vuutv|ws_?time|t|s|u|p|key|code|secret)=)([^&\s"'<>]+)"""
    )

    fun redact(text: String): String {
        if (text.isEmpty()) return text
        return text
            .replace(sensitiveHeader) { "${it.groupValues[1]}${it.groupValues[2]}$MASK" }
            .replace(sensitiveValue) { "${it.groupValues[1]}${it.groupValues[2]}$MASK" }
            .replace(bearerValue) { "${it.groupValues[1]} $MASK" }
            .replace(githubToken, MASK)
            .replace(urlUserInfo, "://$MASK@")
            .replace(signedQuery) { "${it.groupValues[1]}$MASK" }
    }
}
