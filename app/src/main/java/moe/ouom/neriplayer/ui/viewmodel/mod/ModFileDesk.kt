package moe.ouom.neriplayer.ui.viewmodel.mod

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import moe.ouom.neriplayer.mod.pack.ModCode
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.pack.WorkingCopy
import moe.ouom.neriplayer.mod.pack.WorkingFile

/** 文件列表里的一行 */
@Immutable
internal class ModFileEntry(val path: String, val size: Long) {
    val name: String get() = path.substringAfterLast('/')

    /** 在最外层时为空 */
    val folder: String get() = path.substringBeforeLast('/', "")
    val isBinary: Boolean get() = ModCode.isBinary(path)
}

/** 光标和滚动的位置，回到这个文件时用 */
internal class ModCodePlace(val caret: Int, val scroll: Int)

/**
 * 正在编辑的全部文件，只在主线程使用
 *
 * [content] 每敲一个字就换一份新的，所以不是界面状态，列表和标签看的是 [entries]、[changed] 和 [recent]
 */
@Stable
internal class ModFileDesk {
    var content: WorkingCopy = WorkingCopy.of(ModPackage.ofScript(""))
        private set

    /** 装着的那一份，草稿只记和它不同的地方。还没安装时为空 */
    var installed: WorkingCopy? = null
        private set

    /** 改没改过是和它比：装着的那份，或者刚打开时的样子 */
    private var base = content
    private val places = HashMap<String, ModCodePlace>()

    /** 编辑框里正显示着的文件 */
    var open by mutableStateOf(PackPaths.ENTRY)
        private set
    var isPackage by mutableStateOf(false)
        private set
    var entries by mutableStateOf<List<ModFileEntry>>(emptyList())
        private set
    var changed by mutableStateOf<Set<String>>(emptySet())
        private set

    /** 打开过的文件，按第一次打开的先后排，标签就按这个顺序 */
    var recent by mutableStateOf<List<String>>(emptyList())
        private set

    /** [keepPlaces] 为 true 时是同一个模组换了一份内容，光标还停在原处 */
    fun start(content: WorkingCopy, installed: WorkingCopy?, open: String, keepPlaces: Boolean = false) {
        if (!keepPlaces) {
            places.clear()
            recent = emptyList()
        }
        this.installed = installed
        base = installed ?: content
        replace(content)
        enter(open)
    }

    /** 图片和声音可能有几十兆，关掉编辑页就不再留着 */
    fun clear() = start(WorkingCopy.of(ModPackage.ofScript("")), null, PackPaths.ENTRY)

    /** 装好了，或者别处装了新的一份 */
    fun rebase(installed: WorkingCopy) {
        this.installed = installed
        base = installed
        changed = content.changesFrom(base).files.keys
    }

    /** 整个换掉，正在看的文件不在了就要接着 [enter] 另一个 */
    fun replace(next: WorkingCopy) {
        content = next
        isPackage = next.isPackage
        changed = next.changesFrom(base).files.keys
        recent = recent.filter { it in next.paths }
        refresh()
    }

    /** 打字时调用。内容没有变时返回 false */
    fun write(path: String, text: String): Boolean {
        if (content.text(path) == text) return false
        val file = WorkingFile(text)
        content = content.with(path, file)
        val isChanged = !file.isSame(base[path])
        if (isChanged != path in changed) changed = if (isChanged) changed + path else changed - path
        return true
    }

    fun enter(path: String) {
        open = path
        if (path !in recent) recent = (recent + path).takeLast(MAX_RECENT)
    }

    /** 关掉一个标签，返回接着看哪个。关的不是正在看的那个时还看它 */
    fun leave(path: String): String {
        val at = recent.indexOf(path)
        recent = recent - path
        return if (path != open) open else recent.getOrNull(at) ?: recent.lastOrNull() ?: PackPaths.ENTRY
    }

    fun move(from: String, to: String) {
        places.remove(from)?.let { places[to] = it }
        recent = recent.map { if (it == from) to else it }
        if (open == from) open = to
        replace(content.moved(from, to))
    }

    fun keep(path: String, place: ModCodePlace) {
        places[path] = place
    }

    fun place(path: String): ModCodePlace? = places[path]

    /** 列表打开时再算一遍大小，打字时不管它 */
    fun refresh() {
        entries = content.sizes.map { (path, size) -> ModFileEntry(path, size) }.sortedWith(FILE_ORDER)
    }

    private companion object {
        const val MAX_RECENT = 8
    }
}

/** 入口最前面，然后是最外层的文件，再是各个文件夹 */
internal val FILE_ORDER: Comparator<ModFileEntry> = compareBy<ModFileEntry> { it.path != PackPaths.ENTRY }
    .thenBy(String.CASE_INSENSITIVE_ORDER, ModFileEntry::folder).thenBy(String.CASE_INSENSITIVE_ORDER, ModFileEntry::name).thenBy(ModFileEntry::path)
