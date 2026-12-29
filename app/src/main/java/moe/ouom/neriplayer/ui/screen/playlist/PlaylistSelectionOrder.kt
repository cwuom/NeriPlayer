package moe.ouom.neriplayer.ui.screen.playlist

/**
 * 选中的歌按这一页上看到的先后排，搜索结果也是。选了以后又被搜索过滤掉的接在后面，
 * 它们还算在托盘显示的数目里，不能悄悄少掉
 */
internal fun <T, K> selectedInPageOrder(displayed: List<T>, all: List<T>, selected: Set<K>, keyOf: (T) -> K): List<T> {
    if (selected.isEmpty()) return emptyList()
    val shown = displayed.filter { keyOf(it) in selected }
    if (displayed === all) return shown
    val shownKeys = shown.mapTo(HashSet(), keyOf)
    return shown + all.filter { item -> keyOf(item).let { it in selected && it !in shownKeys } }
}
