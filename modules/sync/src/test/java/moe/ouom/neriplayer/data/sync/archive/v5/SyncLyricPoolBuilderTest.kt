package moe.ouom.neriplayer.data.sync.archive.v5

import moe.ouom.neriplayer.data.sync.archive.v4.SyncArchiveV4Objects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 正文池只追加：旧组原样引用，无用正文过半或放不下时才整理 */
class SyncLyricPoolBuilderTest {
    @get:Rule val temporary = TemporaryFolder()
    private val objects by lazy { SyncArchiveV4Objects(temporary.newFolder()) }

    private fun body(index: Int, size: Int = 64 * 1024): ByteArray = "第 $index 段 ".repeat(size).toByteArray().copyOf(size / 4 * 4).let { bytes ->
        // 截断可能落在一个字的中间，用空格补齐保持合法文本
        String(bytes, Charsets.UTF_8).replace('\uFFFD', ' ').toByteArray().copyOf(size).also { out -> for (at in out.indices) if (out[at] == 0.toByte()) out[at] = 32 }
    }

    private fun build(remote: SyncLyricPoolIndex, bodies: List<ByteArray>, maximumBytes: Long = Long.MAX_VALUE,
        maximumBodies: Long = SyncArchiveV5Format.MAX_BODIES): SyncLyricPoolIndex {
        val workspace = temporary.newFolder()
        val reader = SyncLyricGroupReader(objects, workspace) {}
        return SyncLyricPoolBuilder(remote, workspace, reader, { checkNotNull(objects.store(it, false)) }, {}).use { pool ->
            bodies.forEach { pool.use(SyncLyricKey.of(it), it) }
            assertEquals(bodies.distinctBy(SyncLyricKey::of).size.toLong(), pool.liveBodies)
            pool.build(maximumBytes, maximumBodies)
        }.also { index -> requireReadable(index, bodies, reader) }
    }

    private fun requireReadable(index: SyncLyricPoolIndex, bodies: List<ByteArray>, reader: SyncLyricGroupReader) {
        bodies.forEach { assertEquals(it.size, checkNotNull(index.find(SyncLyricKey.of(it))).size) }
        for (group in index.groups) assertEquals(group.keys, reader.identified(group.ref).first.keys)
    }

    private val bodies = (0 until 64).map(::body)

    @Test fun `unchanged lyrics reuse every group and a new one only adds its own`() {
        val first = build(SyncLyricPoolIndex.EMPTY, bodies)
        assertTrue(first.groups.size in 4..6)
        assertEquals(first.groups.map { it.ref }, build(first, bodies).groups.map { it.ref })
        val added = build(first, bodies + body(100))
        assertEquals(1, added.groups.count { it.ref !in first.groups.map(SyncLyricGroup::ref) })
        assertEquals(first.bytes + 64 * 1024, added.bytes)
    }

    @Test fun `unused lyrics stay until they are more than half of their group`() {
        val first = build(SyncLyricPoolIndex.EMPTY, bodies)
        val group = first.groups.first()
        val inGroup = bodies.filter { SyncLyricKey.of(it) in group.keys }
        val fewRemoved = build(first, bodies - inGroup.take(2).toSet())
        assertEquals(first.groups.map { it.ref }.toSet(), fewRemoved.groups.map { it.ref }.toSet())
        val mostRemoved = build(first, bodies - inGroup.dropLast(1).toSet())
        assertTrue(group.ref !in mostRemoved.groups.map { it.ref })
        assertEquals(bodies.size - inGroup.size + 1L, mostRemoved.bodies)
    }

    @Test fun `unused lyrics are dropped only as far as needed to fit the byte or count limit`() {
        val first = build(SyncLyricPoolIndex.EMPTY, bodies)
        // 每组删掉一部分但都不过半，默认会全部保留
        val live = first.groups.flatMapIndexed { at, group -> group.keys.drop(at % 3 + 1) }.toSet().let { keys -> bodies.filter { SyncLyricKey.of(it) in keys } }
        assertEquals(first.bodies, build(first, live).bodies)
        val unused = bodies.size - live.size
        for (tidied in listOf(build(first, live, maximumBytes = first.bytes - 64 * 1024), build(first, live, maximumBodies = first.bodies - 1))) {
            assertTrue(tidied.bodies < first.bodies && tidied.bodies > first.bodies - unused)
            assertTrue(tidied.groups.any { group -> first.groups.any { it === group } })
        }
        assertEquals(live.size.toLong(), build(first, live, maximumBodies = live.size.toLong()).bodies)
    }

    @Test fun `adding one lyric at a time keeps the number of groups small`() {
        var index = SyncLyricPoolIndex.EMPTY
        var rewritten = 0L
        val small = (0 until 120).map { body(it, 2048) }
        for (count in 1..small.size) {
            val known = index.groups.map { it.ref }.toSet()
            index = build(index, small.take(count))
            rewritten += index.groups.filter { it.ref !in known }.sumOf { it.bytes }
            assertTrue("$count lyrics in ${index.groups.size} groups", index.groups.size <= 12)
        }
        assertTrue("rewrote $rewritten bytes", rewritten < 12 * index.bytes)
    }

    @Test fun `a reference without its text stops the publication`() {
        val workspace = temporary.newFolder()
        val failure = assertThrows(IllegalArgumentException::class.java) {
            SyncLyricPoolBuilder(SyncLyricPoolIndex.EMPTY, workspace, SyncLyricGroupReader(objects, workspace) {}, { error("stored") }, {})
                .use { it.use(SyncLyricKey.of(body(1))) }
        }
        assertEquals("Retained legacy lyric body is missing", failure.message)
        assertSame(null, SyncLyricPoolIndex.EMPTY.find(SyncLyricKey.of(body(1))))
    }
}
