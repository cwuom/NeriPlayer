package moe.ouom.neriplayer.platform.netease.api.request

import java.util.UUID

/** 听歌识曲。不要求登录，带上 Cookie 会把周围在放的歌和账号连在一起 */
const val NETEASE_AUDIO_MATCH_URL: String = "https://interface.music.163.com/api/music/audio/match"

fun neteaseAudioMatchParams(fingerprint: String, seconds: Int): Map<String, String> = linkedMapOf(
    "sessionId" to UUID.randomUUID().toString(),
    "algorithmCode" to "shazam_v2",
    "duration" to seconds.toString(),
    "rawdata" to fingerprint,
    "times" to "1",
    "decrypt" to "1"
)
