package moe.ouom.neriplayer.data.local.refresh

import moe.ouom.neriplayer.data.model.SongItem

/** [songs] 里和 [others] 指向同一个文件的那些；同一个文件可能一边记路径，一边记文档地址 */
internal fun songsSharingFiles(songs: List<SongItem>, others: List<SongItem>): List<SongItem> {
    if (songs.isEmpty() || others.isEmpty()) return emptyList()
    val files = HashSet<String>()
    val references = HashSet<String>()
    for (other in others) {
        val reference = localLibraryContentReference(other)
        if (reference != null) references.add(reference)
        (localLibraryFilePath(other) ?: reference)?.let(files::add)
    }
    // 确认移除前可能发生换号，有路径的两条记录不能只凭相同的旧编号互相命中
    return songs.filter { song ->
        val path = localLibraryFilePath(song)
        val reference = localLibraryContentReference(song)
        if (path == null) reference in references else path in files || reference in files
    }
}
