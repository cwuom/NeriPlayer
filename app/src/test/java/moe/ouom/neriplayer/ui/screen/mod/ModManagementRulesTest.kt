package moe.ouom.neriplayer.ui.screen.mod

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.ModInstallPreview
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModLoginSpec
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModMenuItem
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModPermissionRisk
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.manifest.ModSettingType
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.manifest.ModWebLogin
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModHalt
import moe.ouom.neriplayer.ui.screen.mod.account.ModLoginWay
import moe.ouom.neriplayer.ui.screen.mod.account.modLoginSources
import moe.ouom.neriplayer.ui.screen.mod.account.modLoginWays
import moe.ouom.neriplayer.ui.screen.mod.source.LxSourceNames
import moe.ouom.neriplayer.ui.screen.mod.source.ModSourceLogin
import moe.ouom.neriplayer.ui.screen.mod.source.modSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModManagementRulesTest {
    private fun manifest(vararg permissions: String) = ModManifestParser.parse(
        "/**\n * @neri 1\n * @id a.b\n * @name Demo\n" + permissions.joinToString("") { " * @permission $it\n" } + " */"
    )

    private fun installed(vararg permissions: String, grants: Set<String>, contributions: ModContributions = ModContributions()) =
        InstalledMod(manifest(*permissions), sha256 = "", enabled = true, grants = grants, contributions = contributions)

    private fun preview(vararg permissions: String, installed: InstalledMod? = null) =
        ModInstallPreview(manifest(*permissions), ModPackage.ofScript(""), installed)

    private fun songOf(channel: String) = ModSubject.Song(SongItem(1, "晴天", "", "", 0, 1, null, channelId = channel, audioId = "1"))

    private val localSong = ModSubject.Song(SongItem(1, "晴天", "", "", 0, 1, null, mediaUri = "file:///music/a.mp3", localFilePath = "/music/a.mp3"))

    @Test
    fun highRiskPermissionsAreNeverTickedForTheUser() {
        val grants = defaultModGrants(preview("storage", "ui.text", "playback.modify", "network api.example.com"))
        assertEquals(setOf(ModPermission.Storage, ModPermission.Network), grants)
        assertFalse(ModPermission.Network in defaultModGrants(preview("network *")))
        assertEquals("asked for when used", setOf(ModPermission.Menu), defaultModGrants(preview("ui.menu", "ui.vibrate", "player.volume")))
    }

    @Test
    fun updatesKeepEarlierChoicesAndLeaveNewPermissionsUnticked() {
        val before = installed("storage", "ui.toast", "ui.text", grants = setOf("ui.toast", "ui.text"))
        val grants = defaultModGrants(preview("storage", "ui.toast", "ui.text", "ui.menu", installed = before))
        assertEquals(setOf(ModPermission.Toast, ModPermission.Text), grants)
    }

    @Test
    fun lxScriptsAreMarkedAsReachingEverything() {
        val lx = ModManifestParser.parse("/*!\n * @name demo\n */")
        assertEquals(ModPermissionRisk.High, modPermissionRisk(lx, ModPermission.Network))
        assertEquals(ModPermissionRisk.Medium, modPermissionRisk(manifest("network a.com"), ModPermission.Network))
        assertEquals(lx.requestedPermissions, defaultModGrants(ModInstallPreview(lx, ModPackage.ofScript(""), null)))
    }

    @Test
    fun entryPointsDisappearWithTheirPermission() {
        val names = LxSourceNames("", emptyMap())
        val contributions = ModContributions(
            source = ModSourceSpec("Demo", methods = listOf("search"), login = ModLoginSpec()),
            menu = listOf(
                ModMenuItem("m", "Menu", ModIcon.ofManifest("M4 4H20V20H4Z")), ModMenuItem("b", "Broken", ModIcon.ofManifest("nothing"), listOf("local"))
            )
        )
        val all = arrayOf("source", "account", "network a.com", "ui.menu")
        val granted = installed(*all, grants = setOf("source", "account", "ui.menu"), contributions = contributions)
        assertEquals(1, modLoginSources(listOf(granted)).size)
        val entry = modMenuEntries(listOf(granted), songOf("netease")).single()
        assertEquals("Menu", entry.title)
        assertNotNull(entry.icon)
        assertEquals("a broken icon falls back to the usual one", listOf("Menu" to true, "Broken" to false),
            modMenuEntries(listOf(granted), localSong).map { it.title to (it.icon != null) })
        val source = modSources(listOf(granted), names).single()
        assertTrue(source.supports("search", "explore"))
        assertFalse(source.supports("playlists"))
        for (closed in listOf(granted.copy(grants = emptySet()), granted.copy(enabled = false), granted.copy(halt = ModHalt.Faulty))) {
            assertTrue(modLoginSources(listOf(closed)).isEmpty())
            assertTrue(modMenuEntries(listOf(closed), songOf("netease")).isEmpty())
            assertTrue(modSources(listOf(closed), names).isEmpty())
        }
    }

    @Test
    fun aSourceSaysWhetherTheUserHasToSignIn() {
        val names = LxSourceNames("", emptyMap())
        val source = ModSourceSpec("Demo", methods = listOf("playlists", "add"), login = ModLoginSpec())
        val mod = installed("source", "account", grants = setOf("source", "account"), contributions = ModContributions(source = source))
        fun login(mod: InstalledMod) = modSources(listOf(mod), names).single().login
        val signedIn = mod.copy(accountName = "me")
        val expired = signedIn.copy(accountExpired = true)
        assertEquals(ModSourceLogin.Missing, login(mod))
        assertEquals(ModSourceLogin.NotNeeded, login(signedIn))
        assertEquals(ModSourceLogin.Expired, login(expired))
        assertEquals("an account that is not allowed cannot be signed in to", ModSourceLogin.NotNeeded, login(mod.copy(grants = setOf("source"))))
        assertEquals("songs are only added to an account that works", listOf(signedIn), modPlaylistTargets(listOf(mod, signedIn, expired)))
        val open = mod.copy(contributions = ModContributions(source = source.copy(login = null)))
        assertEquals(listOf(open), modPlaylistTargets(listOf(open, open.copy(enabled = false), open.copy(grants = emptySet()))))
        val readOnly = ModContributions(source = source.copy(login = null, methods = listOf("playlists")))
        assertTrue(modPlaylistTargets(listOf(open.copy(contributions = readOnly))).isEmpty())
    }

    @Test
    fun scanningComesLastAmongTheWaysToSignIn() {
        val all = ModLoginSpec(qr = true, web = ModWebLogin("https://example.com"))
        assertEquals(listOf(ModLoginWay.Web, ModLoginWay.Form, ModLoginWay.Code), modLoginWays(all))
        assertEquals(listOf(ModLoginWay.Form), modLoginWays(ModLoginSpec()))
        assertEquals(listOf(ModLoginWay.Code), modLoginWays(ModLoginSpec(form = false, qr = true)))
    }

    @Test
    fun sliderValuesFollowTheDeclaredSteps() {
        val slider = ModSetting("k", ModSettingType.Slider, "T", min = 0.0, max = 3.0, step = 0.1)
        assertEquals(29, modSliderSteps(slider))
        assertEquals(0.3, modSliderValue(slider, 0.31f), 0.0)
        assertEquals(3.0, modSliderValue(slider, 9f), 0.0)
        val free = slider.copy(step = 0.0)
        assertEquals(0, modSliderSteps(free))
        assertEquals(1.2346, modSliderValue(free, 1.23456f), 0.0)
        assertEquals(200, modSliderSteps(slider.copy(max = 9000.0)))
        val fine = ModSetting("k", ModSettingType.Slider, "T", min = 0.0, max = 0.01, step = 0.0001)
        assertEquals("small steps keep their digits", 0.0003, modSliderValue(fine, 0.00031f), 0.0)
    }

    @Test
    fun everyPermissionHasItsOwnExplanation() {
        val texts = ModPermission.entries.map(::modPermissionText)
        assertEquals(texts.size, texts.map { it.title }.toSet().size)
        assertEquals(texts.size, texts.map { it.description }.toSet().size)
    }
}
