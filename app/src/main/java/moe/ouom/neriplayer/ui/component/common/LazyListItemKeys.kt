package moe.ouom.neriplayer.ui.component.common

// 覆盖 LazyColumn 附近的 30 行和两侧各 100 行，长歌单滚动时也只保留一小段
private const val NearbyKeyCount = 256

internal class LazyListItemKeys<T : Any, K : Any>(
    private val buildKey: (Int, T) -> K
) : (Int, T) -> K {
    private class Entry<T, K>(val index: Int, val item: T, val key: K)

    private val entries = arrayOfNulls<Entry<T, K>>(NearbyKeyCount)

    override fun invoke(index: Int, item: T): K {
        val slot = index % entries.size
        val entry = entries[slot]
        if (entry != null && entry.index == index && entry.item === item) return entry.key
        val key = buildKey(index, item)
        entries[slot] = Entry(index, item, key)
        return key
    }
}
