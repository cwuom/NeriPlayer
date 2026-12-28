package moe.ouom.neriplayer.data.model.lyrics

import moe.ouom.neriplayer.data.model.music.MusicPlatform
import com.google.gson.Gson
import moe.ouom.neriplayer.data.model.extension.ModSongInfo
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeContentLabel

data class LyricSyncPersistence(
    val revision: Long = 0L,
    val edited: Boolean? = null,
    val romanized: String? = null,
    val originalRomanized: String? = null,
    val source: MusicPlatform? = null,
    val matchedSongId: String? = null,
    val userOffsetMs: Long = 0L,
    /** 借这一列存模组给的资料：老版本读到不认识的字段会跳过，不必为它升级数据库 */
    val modInfo: ModSongInfo? = null,
    val youtubeContentLabel: YouTubeContentLabel? = null
)

private val lyricPersistenceGson = Gson()

fun LyricSyncPersistence.toPersistenceJson(): String = lyricPersistenceGson.toJson(this)

fun readLyricSyncPersistence(json: String?): LyricSyncPersistence =
    if (json == null) LyricSyncPersistence() else requireNotNull(
        lyricPersistenceGson.fromJson(json, LyricSyncPersistence::class.java)
    ) { "Missing lyric persistence payload" }
