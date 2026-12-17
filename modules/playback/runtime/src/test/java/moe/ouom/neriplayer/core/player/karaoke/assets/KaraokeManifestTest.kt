package moe.ouom.neriplayer.core.player.karaoke.assets

import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KaraokeManifestTest {
    private val hash = "ab".repeat(32)

    @Test
    fun `a complete manifest lists runtime packages and models`() {
        val manifest = usable(manifest(model("m", "standard"), model("l", "ultra")))

        assertEquals(listOf("m", "l"), manifest.models.map { it.id })
        assertEquals(KaraokeModelTier.ULTRA, manifest.model("l")?.tier)
        assertEquals(KaraokeStftLayout(), manifest.model("m")?.layout)
        assertEquals(KaraokeRemoteFile("rt.zip", 10L, hash), manifest.runtimePackages["arm64-v8a"])
    }

    @Test
    fun `the preferred model wins over the recommended tier`() {
        val manifest = usable(manifest(model("m", "standard"), model("l", "ultra")))

        assertEquals("m", manifest.choose("m", KaraokeModelTier.ULTRA)?.id)
        assertEquals("l", manifest.choose("gone", KaraokeModelTier.ULTRA)?.id)
        assertEquals("m", usable(manifest(model("m", "standard"))).choose("", KaraokeModelTier.ULTRA)?.id)
    }

    @Test
    fun `an installed model stays usable when the release replaces it`() {
        val old = usable(manifest(model("m-v1", "standard"), model("l-v1", "ultra")))
        val released = usable(manifest(model("m-v2", "standard"), model("l-v1", "ultra")))

        val merged = released.keepingInstalled(old) { it.id == "m-v1" }

        assertEquals(listOf("m-v2", "l-v1", "m-v1"), merged.models.map { it.id })
        assertEquals(listOf("m-v2", "l-v1"), merged.latestModels.map { it.id })
        assertEquals("m-v2", merged.choose("m-v1", KaraokeModelTier.ULTRA)?.id)
        assertEquals(released, released.keepingInstalled(old) { false })
    }

    @Test
    fun `an installed model stays usable when the release reuses its id for another file`() {
        val longId = "m".repeat(96)
        val entry = model(longId, "standard").replace("$longId.pte", "m.pte")
        val old = usable(manifest(entry))
        val released = usable(manifest(entry.replace(hash, "cd".repeat(32))))

        val merged = released.keepingInstalled(old) { it.file.sha256 == hash }

        assertEquals(listOf("cd".repeat(32), hash), merged.models.map { it.file.sha256 })
        assertEquals(longId, merged.choose(longId, KaraokeModelTier.STANDARD)?.id)
        // 写到磁盘再读回来也不能丢，再次刷新时不会重复保留
        assertEquals(merged, usable(merged.toJson()))
        assertEquals(merged, released.keepingInstalled(merged) { it.file.sha256 == hash })
    }

    @Test
    fun `a renamed entry for the same file is not kept twice`() {
        val old = usable(manifest(model("m", "standard")))
        val released = usable(manifest(model("m", "standard").replace("\"id\":\"m\"", "\"id\":\"m-renamed\"")))

        assertEquals(released, released.keepingInstalled(old) { true })
    }

    @Test
    fun `a stored manifest reads back unchanged`() {
        val heavy = model("p", "ultra").replace("\"tier\"", "\"memoryMb\":330,\"tier\"")
        val manifest = usable(manifest(model("m", "standard"), model("l", "ultra"), heavy))

        assertEquals(listOf(0, 0, 330), manifest.models.map { it.memoryMb })
        assertEquals(KaraokeModelTier.ULTRA, manifest.model("p")?.tier)
        assertEquals(manifest, usable(manifest.toJson()))
    }

    @Test
    fun `newer schemas and runtimes ask for an app update`() {
        assertEquals(KaraokeManifestResult.NeedsNewerApp, parse(manifest(model("m", "standard")).replace("\"schema\":1", "\"schema\":2")))
        assertEquals(KaraokeManifestResult.NeedsNewerApp, parse(manifest(model("m", "standard")).replace("\"rt\"", "\"rt-next\"")))
    }

    @Test
    fun `unusable entries are skipped and an empty list is invalid`() {
        val manifest = usable(
            manifest(
                model("ok", "standard"),
                model("future", "experimental"),
                model("escape", "standard").replace("escape.pte", "../escape.pte"),
                model("nohash", "standard").replace(hash, "xyz"),
                model("layout", "standard").replace("\"tier\"", "\"frames\":1,\"tier\""),
                model("gaps", "standard").replace("\"tier\"", "\"hop\":4096,\"tier\"")
            )
        )

        assertEquals(listOf("ok"), manifest.models.map { it.id })
        assertNull(manifest.model("future"))
        assertEquals(KaraokeManifestResult.Invalid, parse(manifest(model("future", "experimental"))))
        assertEquals(KaraokeManifestResult.Invalid, parse("not json"))
        assertEquals(KaraokeManifestResult.Invalid, parse("{}"))
    }

    @Test
    fun `a layout must overlap its frames and stay within the memory limits`() {
        val layout = KaraokeStftLayout()

        assertTrue(layout.isUsable)
        assertTrue(layout.copy(hop = 2_048).isUsable)
        assertFalse(layout.copy(hop = 2_049).isUsable)
        assertFalse(layout.copy(hop = 4_096).isUsable)
        assertFalse(layout.copy(hop = 2_048, frames = 1_024).isUsable)
        assertFalse(layout.copy(bins = 2_048, hop = 256, frames = 1_025).isUsable)
        assertFalse(KaraokeStftLayout(fftSize = 65_536, hop = 32_768, bins = 32_768, frames = 4_096).isUsable)
    }

    private fun parse(text: String) = parseKaraokeManifest(text, "rt")

    @Test
    fun `the npu version of a model survives saving and is ignored when made for another app version`() {
        val npu = """"npu":{"file":"l.gguf","size":7,"sha256":"$hash","memoryMb":470}"""
        val text = manifest(model("m", "standard"), model("l", "ultra").dropLast(1) + ",$npu}")
        val packages = """"packages":{"v81":{"file":"npu.zip","size":9,"sha256":"$hash"}}"""
        val current = usable(text.dropLast(1) + ""","npuRuntime":{"id":"${KaraokeNpuCatalog.RUNTIME_ID}",$packages}}""")
        val future = usable(text.dropLast(1) + ""","npuRuntime":{"id":"nvs-npu-99",$packages}}""")

        assertNull(current.model("m")?.npu)
        assertEquals(KaraokeNpuWeights(KaraokeRemoteFile("l.gguf", 7L, hash), 470), current.model("l")?.npu)
        assertEquals(KaraokeRemoteFile("npu.zip", 9L, hash), current.npuPackages["v81"])
        assertEquals(current, usable(current.toJson()))
        assertTrue(future.npuPackages.isEmpty())
        assertEquals(listOf("m", "l"), future.models.map { it.id })
    }

    @Test
    fun `an installed npu version stays usable when the release does not mention it`() {
        val npu = """"npu":{"file":"l.gguf","size":7,"sha256":"$hash"}"""
        val old = usable(manifest(model("l", "ultra").dropLast(1) + ",$npu}"))
        val released = usable(manifest(model("l", "ultra")))

        assertEquals(old.models, released.keepingNpu(old) { true }.models)
        assertEquals(released, released.keepingNpu(old) { false })
    }

    @Test
    fun `installed npu weights stay in use until the ones a release replaces them with are installed`() {
        fun withNpu(file: String) = usable(manifest(model("l", "ultra").dropLast(1) + ""","npu":{"file":"$file","size":7,"sha256":"$hash"}}"""))
        val installed = mutableSetOf("old.gguf")
        val released = withNpu("new.gguf")

        val merged = released.keepingNpu(withNpu("old.gguf")) { it.name in installed }
        val model = checkNotNull(merged.model("l"))
        assertEquals("new.gguf", model.npu?.file?.name)
        assertEquals("old.gguf", model.installedNpu { it.name in installed }?.file?.name)
        assertEquals(merged, usable(merged.toJson()))

        installed += "new.gguf"
        assertEquals("new.gguf", model.installedNpu { it.name in installed }?.file?.name)
        assertNull(released.keepingNpu(merged) { it.name in installed }.model("l")?.previousNpu)
        // 清单自己写的旧权重不算数，只认之前装过的
        assertNull(merged.keepingNpu(null) { true }.model("l")?.previousNpu)
    }

    private fun usable(text: String) = (parse(text) as KaraokeManifestResult.Usable).manifest

    private fun model(id: String, tier: String) =
        """{"id":"$id","tier":"$tier","file":"$id.pte","size":5,"sha256":"$hash","gmacsPerSecond":3.5}"""

    private fun manifest(vararg models: String) =
        """{"schema":1,"runtime":{"id":"rt","packages":{"arm64-v8a":{"file":"rt.zip","size":10,"sha256":"$hash"}}},""" +
            """"models":[${models.joinToString(",")}]}"""
}
