package moe.ouom.neriplayer.mod.page

/** 卡片只放一页开头的几块，每一块也只留前面几项，其余的到整页里看 */
fun cardBlocks(blocks: List<ModBlock>): List<ModBlock> = blocks.take(MAX_BLOCKS).changingEvery(::shortened)

private fun shortened(block: ModBlock): ModBlock = when (block) {
    is ListBlock -> block.copy(items = block.items.take(MAX_ROWS), paging = null)
    is SongsBlock -> block.copy(items = block.items.take(if (block.rows > 0) MAX_SHELF else MAX_ROWS), paging = null)
    is CoversBlock -> block.copy(items = block.items.take(if (block.grid) MAX_GRID else MAX_SHELF), paging = null)
    else -> block
}

private const val MAX_BLOCKS = 4
private const val MAX_ROWS = 5
private const val MAX_GRID = 6
private const val MAX_SHELF = 20
