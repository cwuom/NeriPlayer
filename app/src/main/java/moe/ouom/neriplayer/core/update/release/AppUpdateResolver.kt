package moe.ouom.neriplayer.core.update.release

import moe.ouom.neriplayer.core.update.AppUpdateCandidate
import moe.ouom.neriplayer.core.update.AppUpdateCheckResult
import moe.ouom.neriplayer.core.update.AppUpdateDownload
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateException
import moe.ouom.neriplayer.core.update.AppUpdateExternalBuild
import moe.ouom.neriplayer.core.update.InstalledApk
import moe.ouom.neriplayer.core.update.LocalBuild
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel
import java.time.Instant

internal data class AppUpdateFeedSnapshot(
    val release: GitHubRelease,
    val metadata: BuildMetadata,
    val deltaManifest: DeltaManifest?
)

/** 只做判定，不碰网络与文件，方便覆盖各种发布状态 */
internal object AppUpdateResolver {
    private const val SHORT_SHA = 9
    private const val SHORT_SHA_MIN = 7

    fun pickNightly(releases: List<GitHubRelease>): GitHubRelease? =
        releases.firstOrNull { !it.draft && it.tagName.startsWith(AppUpdateFeed.NIGHTLY_TAG_PREFIX) }

    fun resolve(
        channel: AppUpdateChannel,
        feed: AppUpdateFeedSnapshot,
        local: LocalBuild,
        installed: InstalledApk
    ): AppUpdateCheckResult {
        val metadata = feed.metadata
        // build_uuid 相同说明就是当前构建；时间戳不新则不降级
        if (metadata.buildUuid == local.buildUuid || metadata.buildTimestamp <= local.buildTimestamp) {
            return AppUpdateCheckResult.UpToDate(
                latestVersion = metadata.buildVersion,
                currentIsNewer = metadata.buildTimestamp < local.buildTimestamp
            )
        }
        val artifact = pickArtifact(metadata.artifacts, installed.abiPreference)
            ?: return AppUpdateCheckResult.NoCompatibleBuild(metadata.buildVersion)
        val apkAsset = feed.release.asset(artifact.name)
            ?: throw AppUpdateException(AppUpdateError.InvalidMetadata, "Release is missing ${artifact.name}")
        return AppUpdateCheckResult.Available(
            AppUpdateCandidate(
                channel = channel,
                version = metadata.buildVersion,
                buildUuid = metadata.buildUuid,
                buildTimestamp = metadata.buildTimestamp,
                commit = metadata.targetSha,
                title = feed.release.name,
                notes = feed.release.body.orEmpty(),
                notesRelayed = feed.release.relayed,
                pageUrl = feed.release.htmlUrl,
                apk = AppUpdateDownload(artifact.name, apkAsset.downloadUrl, artifact.size, artifact.sha256, apkAsset.apiUrl),
                delta = pickDelta(feed, artifact, installed.sha256)
            )
        )
    }

    /** 同一提交视为已是最新；否则 CI 开始时间晚于本机构建才算更新 */
    fun resolveCiRun(run: GitHubWorkflowRun, local: LocalBuild): AppUpdateCheckResult {
        val version = "${run.headSha.take(SHORT_SHA)} · #${run.runNumber}"
        val localCommit = local.versionName.substringBefore('.')
        if (localCommit.length >= SHORT_SHA_MIN && run.headSha.startsWith(localCommit)) {
            return AppUpdateCheckResult.UpToDate(version, currentIsNewer = false)
        }
        val startedAt = runCatching { Instant.parse(run.runStartedAt ?: run.createdAt).toEpochMilli() }
            .getOrElse { throw AppUpdateException(AppUpdateError.InvalidMetadata, "Invalid CI run time", it) }
        if (startedAt <= local.buildTimestamp) {
            return AppUpdateCheckResult.UpToDate(version, currentIsNewer = true)
        }
        return AppUpdateCheckResult.AvailableExternally(
            AppUpdateExternalBuild(version, run.headSha, run.title, run.htmlUrl, startedAt)
        )
    }

    /** 优先与已安装包相同的单 ABI 包，其次是包含该 ABI 的通用包 */
    fun pickArtifact(artifacts: List<BuildArtifact>, abiPreference: List<String>): BuildArtifact? =
        abiPreference.firstNotNullOfOrNull { abi -> artifacts.firstOrNull { it.abis == listOf(abi) } }
            ?: abiPreference.firstNotNullOfOrNull { abi -> artifacts.firstOrNull { abi in it.abis } }

    private fun pickDelta(
        feed: AppUpdateFeedSnapshot,
        artifact: BuildArtifact,
        installedSha256: String?
    ): AppUpdateDownload? {
        val manifest = feed.deltaManifest?.takeIf { it.buildUuid == feed.metadata.buildUuid } ?: return null
        val patch = manifest.patches.firstOrNull {
            installedSha256 != null && it.from.sha256 == installedSha256 && it.to.sha256 == artifact.sha256
        } ?: return null
        val asset = feed.release.asset(patch.name) ?: return null
        return AppUpdateDownload(patch.name, asset.downloadUrl, patch.size, patch.sha256, asset.apiUrl)
    }
}
