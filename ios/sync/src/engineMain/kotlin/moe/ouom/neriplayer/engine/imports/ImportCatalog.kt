package moe.ouom.neriplayer.engine.imports

/** 平台上的一首歌。[payload] 是调用方自己的歌曲对象，挑中后原样还回去 */
class ImportTrack(
    /** 网易云的歌曲编号或哔哩哔哩的 av 号 */
    val id: Long,
    /** 只有哔哩哔哩的视频才有 */
    val bvid: String?,
    /** 指定了分 P 时的编号 */
    val part: Long?,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val coverUrl: String?,
    val plays: Long?,
    val payload: Any
)

class ImportTrackList(val name: String, val tracks: List<ImportTrack>, val declaredCount: Int)

/** 导入要用到的平台接口，由曲库那一侧实现 */
interface ImportCatalog {
    suspend fun searchNetease(keyword: String): List<ImportTrack>
    suspend fun neteaseSongs(ids: List<Long>): List<ImportTrack>
    suspend fun neteasePlaylist(id: Long): ImportTrackList?
    suspend fun neteaseAlbum(id: Long): ImportTrackList?
    suspend fun searchBili(keyword: String): List<ImportTrack>

    /** [page] 从 1 数，为空时取整个视频 */
    suspend fun biliVideo(bvid: String, page: Int?): ImportTrack?
    suspend fun biliFavorite(id: Long): ImportTrackList?
}
