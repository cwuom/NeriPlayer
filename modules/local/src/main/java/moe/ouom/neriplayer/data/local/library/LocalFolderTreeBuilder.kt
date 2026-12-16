package moe.ouom.neriplayer.data.local.library

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalFolderNode
import moe.ouom.neriplayer.data.model.library.LocalFolderTree

/** 多个存储卷并列时的虚拟顶层，本身不对应真实目录 */
const val LOCAL_FOLDER_TREE_TOP_PATH = ""

/**
 * 按歌曲所在的真实目录建树
 *
 * 存储卷（主存储、SD 卡）直接挂在顶层，不把 `/storage/emulated/0` 拆成三层；
 * 展示起点会跳过“只有一个子目录、自己没有歌”的层级，免得每次都要先点好几层空目录
 */
fun buildLocalFolderTree(
    songs: List<SongItem>,
    directoryOf: (SongItem) -> String?
): LocalFolderTree {
    if (songs.isEmpty()) return LocalFolderTree.Empty
    val top = MutableFolder(LOCAL_FOLDER_TREE_TOP_PATH, "")
    val unresolved = ArrayList<SongItem>()
    songs.forEach { song ->
        val directory = directoryOf(song)
        if (directory.isNullOrBlank() || !directory.startsWith("/")) {
            unresolved += song
        } else {
            top.folderFor(directory).songs += song
        }
    }
    if (top.children.isEmpty()) {
        return LocalFolderTree(root = null, nodesByPath = emptyMap(), unresolvedSongs = unresolved)
    }
    val nodesByPath = HashMap<String, LocalFolderNode>()
    val frozenTop = top.freeze(nodesByPath)
    return LocalFolderTree(
        root = displayRoot(frozenTop),
        nodesByPath = nodesByPath,
        unresolvedSongs = unresolved
    )
}

/**
 * 自己没有歌、又只有一个子目录的层级往下跳
 *
 * 唯一的子目录已经是叶子时停在上一层：顶层至少要列出一个目录，
 * 不能把“所有歌都在 Music 里”展示成一长串歌曲
 */
private fun displayRoot(top: LocalFolderNode): LocalFolderNode {
    var current = top
    while (current.songs.isEmpty() && current.children.size == 1) {
        val onlyChild = current.children.single()
        if (onlyChild.children.isEmpty()) break
        current = onlyChild
    }
    return current
}

private class MutableFolder(val path: String, val name: String) {
    val songs = ArrayList<SongItem>()
    val children = LinkedHashMap<String, MutableFolder>()

    fun folderFor(directory: String): MutableFolder {
        val volumeRoot = storageVolumeRoot(directory)
        var current = children.getOrPut(volumeRoot) { MutableFolder(volumeRoot, volumeRoot) }
        if (directory.length <= volumeRoot.length) return current
        directory.substring(volumeRoot.length).split('/').forEach { segment ->
            if (segment.isEmpty()) return@forEach
            val parent = current
            current = parent.children.getOrPut(segment) {
                MutableFolder("${parent.path.trimEnd('/')}/$segment", segment)
            }
        }
        return current
    }

    fun freeze(nodesByPath: MutableMap<String, LocalFolderNode>): LocalFolderNode {
        val frozenChildren = children.values
            .map { it.freeze(nodesByPath) }
            .sortedWith(compareBy(NaturalNameOrder) { it.name })
        val sortedSongs = songs.sortedWith(compareBy(NaturalNameOrder) { localSongFileName(it) })
        return LocalFolderNode(path, name, sortedSongs, frozenChildren).also { nodesByPath[path] = it }
    }
}
