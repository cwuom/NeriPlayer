package moe.ouom.neriplayer.data.local.database.store

private const val MAX_BATCH_ROWS = 64
private const val MAX_BATCH_CHARACTERS = 1_048_576L

/**
 * 这些行都带着整首歌的内容，歌词很长时按条数分批仍会很大，所以同时按字数切。
 * 取到哪一批才生成哪一批，前面的批次写完就能回收。
 */
internal fun <T> Sequence<T>.payloadBatches(characters: (T) -> Int): Sequence<List<T>> = sequence {
    var batch = ArrayList<T>()
    var used = 0L
    for (row in this@payloadBatches) {
        val size = characters(row)
        if (batch.size == MAX_BATCH_ROWS || batch.isNotEmpty() && used + size > MAX_BATCH_CHARACTERS) {
            yield(batch)
            batch = ArrayList()
            used = 0L
        }
        batch += row
        used += size
    }
    if (batch.isNotEmpty()) yield(batch)
}
