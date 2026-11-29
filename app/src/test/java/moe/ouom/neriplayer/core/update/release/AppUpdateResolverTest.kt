package moe.ouom.neriplayer.core.update.release

import moe.ouom.neriplayer.core.update.AppUpdateCheckResult
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateException
import moe.ouom.neriplayer.core.update.AppUpdateTestFixtures.ARM_SHA
import moe.ouom.neriplayer.core.update.AppUpdateTestFixtures.LOCAL_UUID
import moe.ouom.neriplayer.core.update.AppUpdateTestFixtures.artifact
import moe.ouom.neriplayer.core.update.AppUpdateTestFixtures.deltaManifest
import moe.ouom.neriplayer.core.update.AppUpdateTestFixtures.feed
import moe.ouom.neriplayer.core.update.AppUpdateTestFixtures.installed
import moe.ouom.neriplayer.core.update.AppUpdateTestFixtures.local
import moe.ouom.neriplayer.core.update.LocalBuild
import moe.ouom.neriplayer.core.update.download.InstalledApkInspector
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AppUpdateResolverTest {

    @Test
    fun `newer build offers the APK for the installed ABI with its matching delta`() {
        val result = AppUpdateResolver.resolve(AppUpdateChannel.Release, feed(), local, installed())

        val candidate = (result as AppUpdateCheckResult.Available).candidate
        assertEquals("NeriPlayer-bbbbbbbb.11020000-arm64-v8a.apk", candidate.apk.name)
        assertEquals(ARM_SHA, candidate.apk.sha256)
        assertEquals("arm.npdelta", candidate.delta?.name)
        assertEquals("https://example.invalid/arm.npdelta", candidate.delta?.url)
        assertEquals("NeriPlayer bbbbbbbb.11020000", candidate.title)
    }

    @Test
    fun `same or older builds are up to date and never downgrade`() {
        val same = AppUpdateResolver.resolve(AppUpdateChannel.Release, feed(uuid = LOCAL_UUID), local, installed())
        val older = AppUpdateResolver.resolve(AppUpdateChannel.Release, feed(timestamp = 500L), local, installed())
        val sameTime = AppUpdateResolver.resolve(AppUpdateChannel.Release, feed(timestamp = 1_000L), local, installed())

        assertEquals(AppUpdateCheckResult.UpToDate("bbbbbbbb.11020000", currentIsNewer = false), same)
        assertEquals(AppUpdateCheckResult.UpToDate("bbbbbbbb.11020000", currentIsNewer = true), older)
        assertEquals(AppUpdateCheckResult.UpToDate("bbbbbbbb.11020000", currentIsNewer = false), sameTime)
    }

    @Test
    fun `delta is ignored when it was built for another installed APK or another release`() {
        val otherBase = AppUpdateResolver.resolve(AppUpdateChannel.Release, feed(), local, installed(sha = "e".repeat(64)))
        val unknownBase = AppUpdateResolver.resolve(AppUpdateChannel.Release, feed(), local, installed(sha = null))
        val staleManifest = AppUpdateResolver.resolve(
            AppUpdateChannel.Release, feed(manifest = deltaManifest(buildUuid = LOCAL_UUID)), local, installed()
        )
        val missingAsset = AppUpdateResolver.resolve(AppUpdateChannel.Release, feed(extraAssets = emptyList()), local, installed())

        listOf(otherBase, unknownBase, staleManifest, missingAsset).forEach { result ->
            assertNull((result as AppUpdateCheckResult.Available).candidate.delta)
        }
    }

    @Test
    fun `32-bit install on an arm64 device still gets the arm64-only CI build`() {
        val preference = InstalledApkInspector.abiPreference(setOf("armeabi-v7a"), listOf("arm64-v8a", "armeabi-v7a", "armeabi"))

        val result = AppUpdateResolver.resolve(
            AppUpdateChannel.Ci, feed(artifacts = listOf(artifact("arm64-v8a"))), local, installed(abis = preference)
        )

        assertEquals("NeriPlayer-bbbbbbbb.11020000-arm64-v8a.apk", (result as AppUpdateCheckResult.Available).candidate.apk.name)
    }

    @Test
    fun `builds without the device ABI are reported as incompatible`() {
        val result = AppUpdateResolver.resolve(
            AppUpdateChannel.Ci, feed(artifacts = listOf(artifact("arm64-v8a"))), local, installed(abis = listOf("x86"))
        )

        assertEquals(AppUpdateCheckResult.NoCompatibleBuild("bbbbbbbb.11020000"), result)
    }

    @Test
    fun `release without the chosen APK asset is invalid metadata`() {
        val broken = feed().let { it.copy(release = it.release.copy(assets = emptyList())) }

        try {
            AppUpdateResolver.resolve(AppUpdateChannel.Release, broken, local, installed())
            fail("Missing APK asset was accepted")
        } catch (error: AppUpdateException) {
            assertEquals(AppUpdateError.InvalidMetadata, error.error)
        }
    }

    @Test
    fun `single ABI package wins over a universal one and preference order is kept`() {
        val universal = artifact("universal", abis = listOf("arm64-v8a", "x86_64"))
        val x86 = artifact("x86_64")

        assertEquals(x86, AppUpdateResolver.pickArtifact(listOf(universal, x86), listOf("x86_64", "arm64-v8a")))
        assertEquals(universal, AppUpdateResolver.pickArtifact(listOf(universal, x86), listOf("arm64-v8a")))
        assertNull(AppUpdateResolver.pickArtifact(listOf(x86), listOf("armeabi-v7a")))
    }

    @Test
    fun `master CI runs compare by commit first and start time second`() {
        fun run(sha: String, startedAt: String?) =
            GitHubWorkflowRun(1, sha, 1583, startedAt, "2026-11-29T02:00:00Z", "https://github.com/x/runs/1", "fix: x")
        val local = LocalBuild("uuid", buildTimestamp = 1_795_000_000_000L, versionName = "2986103fb.11291052")

        assertEquals(
            AppUpdateCheckResult.UpToDate("2986103fb · #1583", currentIsNewer = false),
            AppUpdateResolver.resolveCiRun(run("2986103fb4d6", "2030-01-01T00:00:00Z"), local)
        )
        assertEquals(
            AppUpdateCheckResult.UpToDate("aaaaaaaaa · #1583", currentIsNewer = true),
            AppUpdateResolver.resolveCiRun(run("aaaaaaaaaaaa", "2026-01-01T00:00:00Z"), local)
        )
        val newer = AppUpdateResolver.resolveCiRun(run("bbbbbbbbbbbb", null), local) as AppUpdateCheckResult.AvailableExternally
        assertEquals("bbbbbbbbb · #1583", newer.build.version)
        assertEquals("https://github.com/x/runs/1", newer.build.pageUrl)
        try {
            AppUpdateResolver.resolveCiRun(run("cccccccccccc", "not a time"), local)
            fail("Invalid run time was accepted")
        } catch (error: AppUpdateException) {
            assertEquals(AppUpdateError.InvalidMetadata, error.error)
        }
    }

    @Test
    fun `nightly channel takes the newest published nightly release`() {
        val releases = listOf(
            GitHubRelease("nightly-ffff", draft = true),
            GitHubRelease("NeriPlayer-aaaa"),
            GitHubRelease("nightly-eeee", prerelease = true),
            GitHubRelease("nightly-dddd", prerelease = true)
        )

        assertEquals("nightly-eeee", AppUpdateResolver.pickNightly(releases)?.tagName)
        assertNull(AppUpdateResolver.pickNightly(releases.take(2)))
        assertTrue(AppUpdateResolver.pickNightly(emptyList()) == null)
    }
}
