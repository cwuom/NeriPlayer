package moe.ouom.neriplayer.core.update

import moe.ouom.neriplayer.core.update.release.AppUpdateFeedSnapshot
import moe.ouom.neriplayer.core.update.release.BuildArtifact
import moe.ouom.neriplayer.core.update.release.BuildMetadata
import moe.ouom.neriplayer.core.update.release.DeltaManifest
import moe.ouom.neriplayer.core.update.release.DeltaManifestFile
import moe.ouom.neriplayer.core.update.release.DeltaManifestPatch
import moe.ouom.neriplayer.core.update.release.GitHubRelease
import moe.ouom.neriplayer.core.update.release.GitHubReleaseAsset
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel

internal object AppUpdateTestFixtures {
    const val LOCAL_UUID = "11111111-1111-4111-8111-111111111111"
    const val REMOTE_UUID = "22222222-2222-4222-8222-222222222222"
    val INSTALLED_SHA = "a".repeat(64)
    val ARM_SHA = "b".repeat(64)

    val local = LocalBuild(LOCAL_UUID, buildTimestamp = 1_000L, versionName = "aaaaaaaa.11010000")

    fun artifact(abi: String, sha: String = ARM_SHA, abis: List<String> = listOf(abi)) =
        BuildArtifact("NeriPlayer-bbbbbbbb.11020000-$abi.apk", abis, size = 100, sha256 = sha)

    fun feed(
        timestamp: Long = 2_000L,
        uuid: String = REMOTE_UUID,
        artifacts: List<BuildArtifact> = listOf(artifact("arm64-v8a"), artifact("x86_64", "c".repeat(64))),
        manifest: DeltaManifest? = deltaManifest(),
        extraAssets: List<String> = listOf("arm.npdelta")
    ): AppUpdateFeedSnapshot {
        val names = artifacts.map { it.name } + extraAssets
        val release = GitHubRelease(
            tagName = "NeriPlayer-bbbbbbbb.11020000",
            name = "NeriPlayer bbbbbbbb.11020000",
            body = "### 📺 Casting\n- DLNA",
            htmlUrl = "https://github.com/cwuom/NeriPlayer/releases/tag/x",
            assets = names.map { GitHubReleaseAsset(it, "https://example.invalid/$it", 100) }
        )
        val metadata = BuildMetadata(uuid, timestamp, "bbbbbbbb.11020000", "b".repeat(40), artifacts)
        return AppUpdateFeedSnapshot(release, metadata, manifest)
    }

    fun deltaManifest(buildUuid: String = REMOTE_UUID, from: String = INSTALLED_SHA, to: String = ARM_SHA) =
        DeltaManifest(
            buildUuid,
            listOf(
                DeltaManifestPatch(
                    name = "arm.npdelta",
                    size = 30,
                    sha256 = "d".repeat(64),
                    from = DeltaManifestFile("old.apk", 100, from),
                    to = DeltaManifestFile("new.apk", 100, to)
                )
            )
        )

    fun installed(sha: String? = INSTALLED_SHA, abis: List<String> = listOf("arm64-v8a")) =
        InstalledApk(file = null, sha256 = sha, abiPreference = abis)

    fun candidate(
        channel: AppUpdateChannel = AppUpdateChannel.Release,
        delta: AppUpdateDownload? = null,
        uuid: String = REMOTE_UUID
    ) = AppUpdateCandidate(
        channel = channel,
        version = "bbbbbbbb.11020000",
        buildUuid = uuid,
        buildTimestamp = 2_000L,
        commit = "b".repeat(40),
        title = null,
        notes = "",
        pageUrl = null,
        apk = AppUpdateDownload("new.apk", "https://example.invalid/new.apk", 100, ARM_SHA),
        delta = delta
    )
}
