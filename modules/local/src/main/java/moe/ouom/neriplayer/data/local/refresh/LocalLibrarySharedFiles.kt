package moe.ouom.neriplayer.data.local.refresh

import moe.ouom.neriplayer.data.model.SongItem

/** [songs] 里和 [others] 指向同一个文件的那些；同一个文件可能一边记路径，一边记文档地址 */
internal fun songsSharingFiles(songs: List<SongItem>, others: List<SongItem>): List<SongItem> {
    if (songs.isEmpty() || others.isEmpty()) return emptyList()
    val files = others.mapNotNullTo(HashSet(), ::localLibraryFileKey)
    // 只有候选缺少路径时才需要兜底，已经按路径找到的文件不能再用它的旧编号命中另一首歌
    val fallbackReferences by lazy(LazyThreadSafetyMode.NONE) {
        val paths = songs.mapNotNullTo(HashSet(), ::localLibraryFilePath)
        others.mapNotNullTo(HashSet()) { other ->
            if (localLibraryFilePath(other) in paths) null else localLibraryContentReference(other)
        }
    }
    return songs.filter { song ->
        val path = localLibraryFilePath(song)
        val reference = localLibraryContentReference(song)
        path in files || reference in files || (path == null && reference in fallbackReferences)
    }
}
