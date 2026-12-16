package moe.ouom.neriplayer.common.logging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LogRedactorTest {
    @Test
    fun `credentials are masked in the shapes they reach the log`() {
        val secrets = listOf(
            "MUSIC_U=0012ABCDEF; __csrf=deadbeefcafe",
            "Cookie: SESSDATA=s3cr3t%2Cvalue; bili_jct=abcdef012345",
            """{"refresh_token":"1//0gSecretValue","accessToken": "ya29.SecretValue"}""",
            "Authorization: Bearer ghp_0123456789abcdefABCDEF",
            "using ghp_0123456789abcdefABCDEF0123 for sync",
            "token github_pat_11ABCDEFG0123456789_abcdefghij",
            "https://user:hunter2secret@dav.example.com/neri/backup.json",
            "https://music.example.com/rest/stream?id=42&u=alice&t=26719a1196d2a940705a59634eb18eab&s=c19b2d",
            "https://r1.googlevideo.com/videoplayback?itag=251&sig=AOq0QJ8wRQIhSecret&lsig=ACuhSecret",
            """{"code":200,"unikey":"8f2c-qr-key"} https://passport.example.com/scan?qrcode_key=qr99aabbcc""",
            "joinSecret=kT9dSecretRoom, password: hunter2secret",
            "header SAPISIDHASH 1700000000_0123456789abcdef"
        )
        val leaks = listOf(
            "0012ABCDEF", "deadbeefcafe", "s3cr3t", "abcdef012345", "SecretValue", "ghp_", "github_pat_", "hunter2secret",
            "alice", "26719a1196d2a940705a59634eb18eab", "c19b2d", "AOq0QJ8wRQIhSecret", "ACuhSecret", "kT9dSecretRoom",
            "8f2c-qr-key", "qr99aabbcc",
            "1700000000_0123456789abcdef"
        )

        val redacted = secrets.joinToString("\n", transform = LogRedactor::redact)

        leaks.forEach { leak -> assertFalse("$leak leaked in:\n$redacted", redacted.contains(leak)) }
    }

    @Test
    fun `diagnostic values next to credential names stay readable`() {
        val lines = listOf(
            "token=null, password: false, refreshToken=missing",
            "requestToken=1843921, generation=12",
            "cookieCount=12, hasCookie=true, tokenLength=256",
            "song=1974443814 title=Secret Garden state=READY",
            "https://music.163.com/weapi/song/enhance/player/url?ids=1974443814&br=320000"
        )

        lines.forEach { line -> assertEquals(line, LogRedactor.redact(line)) }
    }
}
