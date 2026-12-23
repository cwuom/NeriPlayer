package moe.ouom.neriplayer.mod.pack

import java.io.IOException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.audio.FakeLxPlatforms
import moe.ouom.neriplayer.mod.audio.ModAudio
import moe.ouom.neriplayer.mod.audio.ModMedia
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.page.ImageBlock
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 页面上显示模组自己带的图片 */
class PackedPicturesTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val media = ModMedia()
    private val client = OkHttpClient.Builder().addInterceptor(media).addNetworkInterceptor(media.connections)
        .dns(object : Dns {
            override fun lookup(hostname: String) = throw IOException("nothing may go online: $hostname")
        }).build()

    @Before
    fun setUp() = HostEngine.require()

    private fun pack(picture: ByteArray, version: String = "a") = ModPackage.ofScript(
        neri(
            """
            // $version
            neri.ui.page({ id: 'main', title: 'P', load: () => ['assets/a.png', './assets/封面 1.webp', 'assets/none.png', 'mod.js', 'https://mod-files.invalid/$ID/x/assets/a.png']
              .map((url) => ({ type: 'image', url })) })
            """.trimIndent(), "permission ui.page", "permission network *"
        )
    ).with("assets/a.png", picture).with("assets/封面 1.webp", picture)

    private suspend fun ModTestHarness.pictures(): List<String?> {
        val view = manager.pages.open(ID, ModPageTarget("main")).also { it.load() }
        return view.state.value.blocks.map { (it as ImageBlock).url }.also { view.close() }
    }

    private fun load(url: String): Pair<String?, ByteArray> =
        client.newCall(Request.Builder().url(url).build()).execute().use { it.body.contentType()?.toString() to it.body.bytes() }

    @Test
    fun picturesComeOutOfThePackageAndNeverFromTheNetwork() = runBlocking {
        ModTestHarness(folder.root).use { harness ->
            ModAudio(harness.manager, FakeLxPlatforms(), media, harness.clock::get)
            val picture = byteArrayOf(1, 2, 3)
            val mod = harness.install(pack(picture))
            val shown = harness.pictures()
            assertEquals("only pictures of the package, and no address the mod made up", listOf(true, true, false, false, false), shown.map { it != null })
            assertTrue(harness.log(ID), "assets/none.png" in harness.log(ID))
            for ((url, type) in shown.filterNotNull() zip listOf("image/png", "image/webp")) {
                val (found, bytes) = load(url)
                assertEquals(type, found)
                assertArrayEquals(picture, bytes)
            }
            assertNull("a script is not a picture", PackedPictures.addressOf(mod, "mod.js"))

            harness.install(pack(ByteArray(PackedPictures.MAX_BYTES + 1), version = "b"))
            val updated = checkNotNull(harness.pictures().first())
            assertNotEquals("an old picture is not shown from the cache", shown.first(), updated)
            assertThrows(IOException::class.java) { load(updated) }
            assertTrue(harness.log(ID), "at most 4 MB" in harness.log(ID))

            harness.manager.uninstall(ID)
            assertThrows("the mod is gone", IOException::class.java) { load(updated) }
            assertThrows(IOException::class.java) { load("https://mod-files.invalid/$ID/x/mod.js") }
            assertFalse(ModMedia.isForMod(Request.Builder().url(updated).build()))
        }
    }
}
