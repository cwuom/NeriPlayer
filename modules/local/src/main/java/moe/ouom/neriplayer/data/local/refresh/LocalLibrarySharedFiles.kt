package moe.ouom.neriplayer.data.local.refresh

import moe.ouom.neriplayer.data.model.SongItem

/** [songs] 里和 [others] 指向同一个文件的那些；同一个文件可能一边记路径，一边记文档地址 */
internal fun songsSharingFiles(songs: List<SongItem>, others: List<SongItem>): List<SongItem> {
    if (songs.isEmpty() || others.isEmpty()) return emptyList()
    val files = others.flatMapTo(HashSet(), ::libraryKeysOf)
    return songs.filter { song -> libraryKeysOf(song).any(files::contains) }
}
