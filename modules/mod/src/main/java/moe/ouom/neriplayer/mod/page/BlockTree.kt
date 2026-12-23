package moe.ouom.neriplayer.mod.page

/** 连同装在里面的，按画出来的先后 */
fun List<ModBlock>.everyBlock(): Sequence<ModBlock> = asSequence().flatMap { block ->
    if (block is ModHolderBlock) sequenceOf(block) + block.inside.everyBlock() else sequenceOf(block)
}

/** 编号在一页里不重复，所以不管装在哪一层都找得到 */
fun List<ModBlock>.findBlock(key: String): ModBlock? {
    for (block in this) {
        if (block.key == key) return block
        if (block is ModHolderBlock) block.inside.findBlock(key)?.let { return it }
    }
    return null
}

/** 只换掉 [key] 那一块。没有它时返回原来的列表，经过的几层以外都还是原来的对象 */
fun List<ModBlock>.replacing(key: String, change: (ModBlock) -> ModBlock): List<ModBlock> = changing { block ->
    when {
        block.key == key -> change(block)
        block is ModHolderBlock -> block.withInside { it.replacing(key, change) }
        else -> block
    }
}

/** 每一块都看一遍，先里面后外面 */
fun List<ModBlock>.changingEvery(change: (ModBlock) -> ModBlock): List<ModBlock> = changing { block ->
    change(if (block is ModHolderBlock) block.withInside { it.changingEvery(change) } else block)
}

private inline fun List<ModBlock>.changing(change: (ModBlock) -> ModBlock): List<ModBlock> {
    val next = map(change)
    return if (next.indices.all { next[it] === this[it] }) this else next
}

/** [block] 和它里面的以外，这一页还用掉了哪些编号 */
internal fun List<ModBlock>.keysBeside(block: ModBlock): Set<String> {
    if (block !is ModHolderBlock) return emptySet()
    val own = block.inside.everyBlock().mapTo(HashSet(), ModBlock::key)
    return everyBlock().map(ModBlock::key).filterNotTo(HashSet()) { it in own }
}
