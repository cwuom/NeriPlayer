package moe.ouom.neriplayer.core.player.lyrics.align.assets

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeImportSource
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeInstallException
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeRuntimeCatalog
import moe.ouom.neriplayer.core.player.karaoke.assets.TwoBuildRuntime
import moe.ouom.neriplayer.core.player.karaoke.assets.abandonBuild
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class LyricAlignInstallerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val release by lazy { LyricAlignReleaseServer(folder.root) }

    @After
    fun tearDown() = release.close()

    @Test
    fun `everything is downloaded and verified and the runtime of karaoke is shared`() {
        release.publish()
        release.installRuntime()
        val progress = ArrayList<Pair<Long, Long>>()
        val installer = release.installer()
        assertNull(installer.installed())

        val assets = runBlocking { installer.install { done, total -> progress += done to total } }

        assertArrayEquals(LyricAlignReleaseServer.MODEL, assets.model.readBytes())
        assertArrayEquals(LyricAlignReleaseServer.PRONUNCIATION, assets.pronunciation.readBytes())
        assertEquals(ScoreLayout(127, voiced = false), assets.scores)
        assertEquals(750_000L to 750_000L, progress.last())
        assertEquals(progress.sortedBy { it.first }, progress)
        assertFalse("rt.zip" in release.requested)
        assertEquals(assets, installer.installed())
    }

    @Test
    fun `arm64 without LSE gets the shared runtime from karaoke even with the original lyric manifest`() {
        val archive = KaraokeRuntimeCatalog.baselineArchive.name
        LyricAlignReleaseServer(folder.root, KaraokeRuntimeCatalog("Features: fp asimd")).use { server ->
            server.publish(runtime = ByteArray(100))
            val installer = server.installer()
            val error = assertThrows(KaraokeInstallException::class.java) {
                runBlocking { installer.install { _, _ -> } }
            }
            assertEquals(KaraokeInstallFailure.NOT_PUBLISHED, error.failure)
            assertEquals(
                listOf("/release/$LYRIC_ALIGN_MANIFEST_NAME", "/karaoke/$archive"),
                server.requestedPaths
            )
            server.installRuntime()
            val installed = runBlocking { installer.install { _, _ -> } }
            assertEquals(server.runtimes.runtimeDirectory(LyricAlignReleaseServer.ABI), installed.runtimeDirectory)
            assertEquals(listOf(LYRIC_ALIGN_MANIFEST_NAME, "t.pte", "pron.bin"), server.requested.takeLast(3))
        }
    }

    @Test
    fun `a missing or damaged accelerated runtime on the karaoke page does not stop the lyrics`() {
        for (published in listOf(null, ByteArray(TwoBuildRuntime.fastZip.size))) {
            LyricAlignReleaseServer(folder.newFolder(), TwoBuildRuntime.catalog).use { server ->
                server.publish(runtime = TwoBuildRuntime.plainZip)
                published?.let { server.files["fast.zip"] = it }
                val progress = ArrayList<Pair<Long, Long>>()

                val installed = runBlocking { server.installer().install { done, total -> progress += done to total } }

                assertEquals(
                    listOf("/release/$LYRIC_ALIGN_MANIFEST_NAME", "/karaoke/fast.zip", "/release/rt.zip", "/release/t.pte", "/release/pron.bin"),
                    server.requestedPaths
                )
                assertEquals(LyricAlignReleaseServer.ABI, installed.runtimeDirectory.name)
                val total = 750_000L + TwoBuildRuntime.plainZip.size
                assertEquals(total to total, progress.last())
            }
        }
    }

    @Test
    fun `an sme device takes the accelerated runtime from karaoke when it is there`() {
        LyricAlignReleaseServer(folder.root, TwoBuildRuntime.catalog).use { server ->
            server.publish(runtime = TwoBuildRuntime.plainZip)
            server.files["fast.zip"] = TwoBuildRuntime.fastZip
            val installed = runBlocking { server.installer().install { _, _ -> } }
            assertEquals("${LyricAlignReleaseServer.ABI}-sme", installed.runtimeDirectory.name)
            assertFalse("rt.zip" in server.requested)
        }
    }

    @Test
    fun `lyric alignment also avoids a runtime that could not be loaded`() {
        LyricAlignReleaseServer(folder.root, TwoBuildRuntime.catalog).use { server ->
            server.publish(runtime = TwoBuildRuntime.plainZip)
            server.files["fast.zip"] = TwoBuildRuntime.fastZip
            val builds = TwoBuildRuntime.catalog.buildsFor(LyricAlignReleaseServer.ABI)
            val failed = runBlocking { server.installer().install { _, _ -> } }
            abandonBuild(checkNotNull(failed.runtimeDirectory.parentFile), builds.first(), builds)
            assertNull(server.installer().installed())
            server.requested.clear()

            val installed = runBlocking { server.installer().install { _, _ -> } }

            assertEquals(LyricAlignReleaseServer.ABI, installed.runtimeDirectory.name)
            assertEquals(listOf(LYRIC_ALIGN_MANIFEST_NAME, "rt.zip"), server.requested)
        }
    }

    @Test
    fun `the original runtime already on an sme device is used without another download`() {
        LyricAlignReleaseServer(folder.root).use { it.installRuntime() }
        LyricAlignReleaseServer(folder.root, KaraokeRuntimeCatalog("Features: fp asimd atomics sme")).use { server ->
            server.publish(runtime = ByteArray(100))
            val installed = runBlocking { server.installer().install { _, _ -> } }
            assertEquals(LyricAlignReleaseServer.ABI, installed.runtimeDirectory.name)
            assertEquals(listOf(LYRIC_ALIGN_MANIFEST_NAME, "t.pte", "pron.bin"), server.requested)
        }
    }

    @Test
    fun `a newer model replaces the old one and changes the version`() {
        release.publish()
        release.installRuntime()
        val old = runBlocking { release.installer().install { _, _ -> } }
        release.publish(model = ByteArray(1_000) { 3 })
        release.requested.clear()

        val new = runBlocking { release.installer().install { _, _ -> } }

        assertNotEquals(old.version, new.version)
        assertFalse(old.model.exists())
        assertEquals(old.pronunciation, new.pronunciation)
        assertEquals(listOf(LYRIC_ALIGN_MANIFEST_NAME, "t.pte"), release.requested)
    }

    @Test
    fun `a second model published later is downloaded on its own`() {
        release.publish()
        release.installRuntime()
        val one = runBlocking { release.installer().install { _, _ -> } }
        assertNull(one.second)
        val checker = ByteArray(2_000) { 5 }
        release.publish(second = checker)
        // 发布页上有了新的，装好的在更新以前照样能用
        assertEquals(one, release.installer().installed())
        release.requested.clear()

        val both = runBlocking { release.installer().install { _, _ -> } }

        assertEquals(listOf(LYRIC_ALIGN_MANIFEST_NAME, "c.pte"), release.requested)
        assertArrayEquals(checker, checkNotNull(both.second).readBytes())
        assertEquals(one.model, both.model)
        assertNotEquals(one.version, both.version)
        assertEquals(both, release.installer().installed())
        assertTrue(checkNotNull(both.second).delete())
        assertNull(release.installer().installed())
    }

    @Test
    fun `an import without the second model asks for it`() {
        release.publish(second = ByteArray(2_000) { 5 })
        release.installRuntime()

        val incomplete = release.pack(LYRIC_ALIGN_MANIFEST_NAME, "t.pte", "pron.bin")
        assertEquals(KaraokeInstallFailure.INCOMPLETE_FILES, importFailure(listOf(incomplete)))

        assertNotNull(import(*release.picked("c.pte").toTypedArray()).second)
        release.installer().delete()
        assertNotNull(import(release.pack(LYRIC_ALIGN_MANIFEST_NAME, "t.pte", "pron.bin", "c.pte")).second)
    }

    @Test
    fun `deleting removes the model but not the runtime karaoke may be using`() {
        release.publish()
        release.installRuntime()
        val assets = runBlocking { release.installer().install { _, _ -> } }

        release.installer().delete()

        assertNull(release.installer().installed())
        assertFalse(assets.model.exists())
        assertTrue(release.runtimes.isRuntimeInstalled(LyricAlignReleaseServer.ABI))
    }

    @Test
    fun `nothing is installed while any file is missing`() {
        release.publish()
        release.installRuntime()
        val assets = runBlocking { release.installer().install { _, _ -> } }

        assertTrue(assets.pronunciation.delete())
        assertNull(release.installer().installed())

        runBlocking { release.installer().install { _, _ -> } }
        assertTrue(assets.runtimeDirectory.deleteRecursively())
        assertNull(release.installer().installed())
    }

    @Test
    fun `every way an install can fail has its own reason`() {
        assertEquals(KaraokeInstallFailure.NOT_PUBLISHED, installFailure())

        // 没装过卡拉 OK，清单里又没有这台设备的运行库
        release.publish()
        assertEquals(KaraokeInstallFailure.NOT_PUBLISHED, installFailure())

        // 压缩包里不是应用认识的运行库
        release.publish(runtime = ByteArray(100) { 1 })
        assertEquals(KaraokeInstallFailure.CORRUPTED, installFailure())

        release.publish(schema = LYRIC_ALIGN_MANIFEST_SCHEMA + 1)
        assertEquals(KaraokeInstallFailure.APP_TOO_OLD, installFailure())

        release.files[LYRIC_ALIGN_MANIFEST_NAME] = "{}".toByteArray()
        assertEquals(KaraokeInstallFailure.CORRUPTED, installFailure())
    }

    @Test
    fun `a failed update keeps the installed files usable`() {
        release.publish()
        release.installRuntime()
        val assets = runBlocking { release.installer().install { _, _ -> } }
        release.publish(model = ByteArray(1_000) { 3 })
        release.files["t.pte"] = ByteArray(1_000) { 4 }

        assertEquals(KaraokeInstallFailure.CORRUPTED, installFailure())

        assertEquals(assets, release.installer().installed())
        assertTrue(assets.model.exists())
    }

    @Test
    fun `one offline package is enough`() {
        release.publish()
        release.installRuntime()

        val assets = import(release.pack(LYRIC_ALIGN_MANIFEST_NAME, "t.pte", "pron.bin", folder = "lyric-alignment/"))

        assertArrayEquals(LyricAlignReleaseServer.MODEL, assets.model.readBytes())
        assertArrayEquals(LyricAlignReleaseServer.PRONUNCIATION, assets.pronunciation.readBytes())
        assertEquals(assets, release.installer().installed())
        assertTrue(release.requested.isEmpty())
        // 临时副本用完就删
        assertTrue(checkNotNull(folder.root.resolve("lyric-align/downloads").list()).isEmpty())
    }

    @Test
    fun `the files can also be chosen one by one in any order`() {
        release.publish()
        release.installRuntime()

        assertEquals(KaraokeInstallFailure.INCOMPLETE_FILES, importFailure(release.picked("t.pte", LYRIC_ALIGN_MANIFEST_NAME)))
        assertNull(release.installer().installed())

        val assets = import(*release.picked("pron.bin").toTypedArray())
        assertEquals(assets, release.installer().installed())
        assertEquals(assets, import(*release.picked("pron.bin", "t.pte").toTypedArray()))
    }

    @Test
    fun `without the runtime the import asks for the rest`() {
        release.publish(runtime = ByteArray(100) { 1 })

        assertEquals(
            KaraokeInstallFailure.INCOMPLETE_FILES,
            importFailure(listOf(release.pack(LYRIC_ALIGN_MANIFEST_NAME, "t.pte", "pron.bin", "rt.zip")))
        )
        // 认出来的已经留下，装好运行库就能用
        release.installRuntime()
        assertNotNull(release.installer().installed())
    }

    @Test
    fun `an incomplete newer package does not replace what works`() {
        release.publish()
        release.installRuntime()
        val old = import(release.pack(LYRIC_ALIGN_MANIFEST_NAME, "t.pte", "pron.bin"))
        release.publish(model = ByteArray(1_000) { 3 })

        assertEquals(KaraokeInstallFailure.INCOMPLETE_FILES, importFailure(release.picked(LYRIC_ALIGN_MANIFEST_NAME)))
        assertEquals(old, release.installer().installed())

        val new = import(release.pack(LYRIC_ALIGN_MANIFEST_NAME, "t.pte"))
        assertNotEquals(old.version, new.version)
        assertFalse(old.model.exists())
    }

    @Test
    fun `a newer version can also be imported bit by bit`() {
        release.publish()
        release.installRuntime()
        val old = import(release.pack(LYRIC_ALIGN_MANIFEST_NAME, "t.pte", "pron.bin"))
        release.publish(model = ByteArray(1_000) { 3 })
        assertEquals(KaraokeInstallFailure.INCOMPLETE_FILES, importFailure(release.picked(LYRIC_ALIGN_MANIFEST_NAME)))
        // 换了一个安装器，相当于重启过应用
        assertEquals(old, release.installer().installed())

        val new = import(*release.picked("t.pte").toTypedArray())

        assertNotEquals(old.version, new.version)
        assertEquals(new, release.installer().installed())
        assertNull(release.store.readPendingManifest())

        release.publish(model = ByteArray(1_000) { 4 })
        assertEquals(KaraokeInstallFailure.INCOMPLETE_FILES, importFailure(release.picked(LYRIC_ALIGN_MANIFEST_NAME)))
        release.installer().delete()
        assertNull(release.store.readPendingManifest())
    }

    @Test
    fun `only the files this device needs are taken out of a package`() {
        release.publish()
        release.installRuntime()
        release.files["other.pte"] = ByteArray(5_000_000)
        val sizes = ArrayList<Long>()
        val downloads = folder.root.resolve("lyric-align/downloads")
        val pack = release.pack("other.pte", "pron.bin", LYRIC_ALIGN_MANIFEST_NAME, "t.pte")
        val last = KaraokeImportSource { release.source(ByteArray(1)).open().also { sizes += downloads.listFiles()!!.map { it.length() } } }

        import(pack, last)

        // 压缩包本身有一份副本；没用的那个不在清单里，不会解开
        assertTrue(sizes.toString(), sizes.none { it >= 5_000_000 })
    }

    @Test
    fun `files that do not belong here are refused`() {
        release.publish()
        release.installRuntime()
        release.files["notes.txt"] = "hello".toByteArray()
        release.files["broken.zip"] = "PK broken".toByteArray()

        // 没有清单就认不出模型
        listOf("t.pte", "notes.txt", "broken.zip").forEach {
            assertEquals(it, KaraokeInstallFailure.UNRECOGNIZED_FILE, importFailure(release.picked(it)))
        }
        assertEquals(KaraokeInstallFailure.UNRECOGNIZED_FILE, importFailure(listOf(release.pack("t.pte"))))
        assertEquals(KaraokeInstallFailure.STORAGE, importFailure(listOf(KaraokeImportSource { throw IOException() })))

        release.publish(schema = LYRIC_ALIGN_MANIFEST_SCHEMA + 1)
        assertEquals(KaraokeInstallFailure.APP_TOO_OLD, importFailure(release.picked(LYRIC_ALIGN_MANIFEST_NAME)))
        val pack = release.pack(LYRIC_ALIGN_MANIFEST_NAME, "t.pte", "pron.bin")
        assertEquals(KaraokeInstallFailure.APP_TOO_OLD, importFailure(listOf(pack)))
    }

    @Test
    fun `a device without a runtime is not supported`() {
        release.publish()
        val installer = release.installer(abi = null)

        assertFalse(installer.supported)
        assertNull(installer.installed())
        val pack = release.pack(LYRIC_ALIGN_MANIFEST_NAME, "t.pte", "pron.bin")
        val error = assertThrows(KaraokeInstallException::class.java) {
            runBlocking { installer.importFiles(listOf(pack)) }
        }
        assertEquals(KaraokeInstallFailure.NOT_PUBLISHED, error.failure)
    }

    private fun import(vararg sources: KaraokeImportSource) =
        runBlocking { release.installer().importFiles(sources.asList()) }

    private fun importFailure(sources: List<KaraokeImportSource>) =
        assertThrows(KaraokeInstallException::class.java) { import(*sources.toTypedArray()) }.failure

    private fun installFailure(): KaraokeInstallFailure = assertThrows(KaraokeInstallException::class.java) {
        runBlocking { release.installer().install { _, _ -> } }
    }.failure
}
