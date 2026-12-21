package moe.ouom.neriplayer.core.player.karaoke.assets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class KaraokeRuntimeCatalogTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val arm64 = "arm64-v8a"
    private val original = KaraokeRemoteFile("original.zip", 10, "a".repeat(64))
    private val published = mapOf(arm64 to original, "x86_64" to original)
    private val modern = KaraokeRuntimeCatalog("Features: fp asimd atomics crc32")
    private val baseline = KaraokeRuntimeCatalog("Features: fp asimd crc32")

    @Test
    fun `arm64 only uses the original runtime when all cores advertise atomics`() {
        val compatible = checkNotNull(baseline.archiveFor(arm64, published))
        assertNotEquals(original, compatible)
        assertEquals(original, modern.archiveFor(arm64, published))
        for (info in listOf("", "Hardware: atomics", "Features: atomics2", "Features: atomics\nFeatures: fp asimd")) {
            assertEquals(compatible, KaraokeRuntimeCatalog(info).archiveFor(arm64, published))
        }
        assertEquals(original, baseline.archiveFor("x86_64", published))
        assertNull(baseline.archiveFor("armeabi-v7a", published))
        assertNull(KaraokeRuntimeCatalog.selectAbi(listOf(arm64, "armeabi-v7a"), false))
    }

    @Test
    fun `an emulator advertising sme2 without sme must not run sme kernels`() {
        val emulator = KaraokeRuntimeCatalog("Features: fp asimd atomics sme2")
        val phone = KaraokeRuntimeCatalog("Features: fp asimd atomics sme sme2")

        assertEquals(baseline.archiveFor(arm64, published), emulator.archiveFor(arm64, published))
        assertEquals(original, phone.archiveFor(arm64, published))
    }

    @Test
    fun `the accelerated runtime is only offered where every core has sme and none has sme2`() {
        val accelerated = KaraokeRuntimeCatalog("Features: fp asimd atomics sme")
        assertEquals(listOf(KaraokeRuntimeCatalog.smeArchive, original), accelerated.archivesFor(arm64, published))
        assertEquals(listOf(original), accelerated.archivesFor("x86_64", published))

        val others = listOf("atomics sme sme2", "atomics sme\nFeatures: atomics", "atomics sme\nFeatures: atomics sme sme2")
        for (features in others) {
            assertEquals(listOf(original), KaraokeRuntimeCatalog("Features: $features").archivesFor(arm64, published))
        }
    }

    @Test
    fun `the original runtime keeps working until the accelerated one is installed`() {
        val previous = KaraokeAssetStore(folder.root, modern).also { it.stubRuntime() }
        val current = KaraokeAssetStore(folder.root, KaraokeRuntimeCatalog("Features: atomics sme"))
        assertTrue(current.isRuntimeInstalled(arm64))
        assertFalse(current.isBestRuntimeInstalled(arm64))
        assertEquals(previous.runtimeDirectory(arm64), current.runtimeDirectory(arm64))

        current.stubRuntime(File(previous.runtimeDirectory(arm64).parentFile, "arm64-v8a-sme"))
        assertTrue(current.isBestRuntimeInstalled(arm64))
        assertNotEquals(previous.runtimeDirectory(arm64), current.runtimeDirectory(arm64))
    }

    private fun KaraokeRuntimeCatalog.archiveFor(abi: String, packages: Map<String, KaraokeRemoteFile>) =
        archivesFor(abi, packages).firstOrNull()

    private fun KaraokeAssetStore.stubRuntime(directory: File = runtimeDirectory(arm64)) {
        directory.mkdirs()
        checkNotNull(catalog.librariesFor(arm64)).forEach { File(directory, it.fileName).writeText("stub") }
    }

    @Test
    fun `a changed accelerated runtime gives way to the intact original one and is offered again`() {
        val store = KaraokeAssetStore(folder.root, TwoBuildRuntime.catalog)
        val parent = checkNotNull(store.runtimeDirectory(arm64).parentFile)
        TwoBuildRuntime.place(parent, "$arm64-sme", "changed")
        TwoBuildRuntime.place(parent, arm64, "plain")
        assertTrue(store.isBestRuntimeInstalled(arm64))

        assertEquals(arm64, firstTrustedBuild(parent, TwoBuildRuntime.catalog.buildsFor(arm64))?.directoryName)

        assertFalse(store.isBestRuntimeInstalled(arm64))
        assertTrue(store.isRuntimeInstalled(arm64))
        assertEquals(File(parent, arm64), store.runtimeDirectory(arm64))

        TwoBuildRuntime.place(parent, "$arm64-sme", "fast")
        assertEquals("$arm64-sme", firstTrustedBuild(parent, TwoBuildRuntime.catalog.buildsFor(arm64))?.directoryName)
        assertTrue(File(parent, arm64).exists())
    }

    @Test
    fun `a runtime that could not be loaded is not chosen again after a restart`() {
        val builds = TwoBuildRuntime.catalog.buildsFor(arm64)
        val parent = checkNotNull(KaraokeAssetStore(folder.root, TwoBuildRuntime.catalog).runtimeDirectory(arm64).parentFile)
        TwoBuildRuntime.place(parent, "$arm64-sme", "fast")

        abandonBuild(parent, builds.first(), builds)

        val restarted = KaraokeAssetStore(folder.root, TwoBuildRuntime.catalog)
        assertFalse(restarted.isRuntimeInstalled(arm64))
        assertEquals(File(parent, arm64), restarted.runtimeDirectory(arm64))
        assertEquals(listOf(TwoBuildRuntime.plainArchive), restarted.runtimeArchives(arm64, TwoBuildRuntime.packages))
        // 文件又出现了也不选它
        TwoBuildRuntime.place(parent, "$arm64-sme", "fast")
        assertNull(firstTrustedBuild(parent, builds))
        TwoBuildRuntime.place(parent, arm64, "plain")
        assertEquals(arm64, firstTrustedBuild(parent, builds)?.directoryName)
        assertTrue(restarted.isBestRuntimeInstalled(arm64))
    }

    @Test
    fun `the last runtime is tried again and a republished one gets a new chance`() {
        val builds = TwoBuildRuntime.catalog.buildsFor(arm64)
        val parent = folder.root
        TwoBuildRuntime.place(parent, arm64, "plain")
        abandonBuild(parent, builds.last(), builds)
        assertEquals(builds, usableBuilds(parent, builds))
        assertEquals(arm64, firstTrustedBuild(parent, builds)?.directoryName)

        abandonBuild(parent, builds.first(), builds)
        assertEquals(listOf(builds.last()), usableBuilds(parent, builds))
        val fixed = KaraokeRuntimeBuild("$arm64-sme", listOf(KaraokeRuntimeLibrary("libexecutorch.so", "f".repeat(64))))
        assertEquals(listOf(fixed), usableBuilds(parent, listOf(fixed)))
    }

    @Test
    fun `without any intact runtime nothing is loaded and the next install brings one`() {
        val store = KaraokeAssetStore(folder.root, TwoBuildRuntime.catalog)
        val parent = checkNotNull(store.runtimeDirectory(arm64).parentFile)
        val builds = TwoBuildRuntime.catalog.buildsFor(arm64)
        assertNull(firstTrustedBuild(parent, builds))

        TwoBuildRuntime.place(parent, arm64, "changed")
        assertTrue(store.isRuntimeInstalled(arm64))
        assertNull(firstTrustedBuild(parent, builds))
        assertFalse(store.isRuntimeInstalled(arm64))
    }

    @Test
    fun `a pre-upgrade arm64 runtime cannot satisfy the baseline installation or hashes`() {
        val previous = KaraokeAssetStore(folder.root, modern)
        val current = KaraokeAssetStore(folder.root, baseline)
        val oldLibraries = checkNotNull(modern.librariesFor(arm64))
        for (library in oldLibraries) {
            File(previous.runtimeDirectory(arm64), library.fileName).apply { parentFile?.mkdirs() }.writeText("old")
        }
        assertTrue(previous.isRuntimeInstalled(arm64))
        assertFalse(current.isRuntimeInstalled(arm64))
        val newLibraries = checkNotNull(baseline.librariesFor(arm64))
        assertEquals(oldLibraries.map { it.fileName }, newLibraries.map { it.fileName })
        assertNotEquals(oldLibraries.last().sha256, newLibraries.last().sha256)
        assertEquals(previous.runtimeDirectory("x86_64"), current.runtimeDirectory("x86_64"))
    }
}
