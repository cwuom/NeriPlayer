package moe.ouom.neriplayer.core.update.release

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json

/** GitHub Release 与发布流水线写出的 build-metadata.json / delta-manifest.json */
internal object AppUpdateFeed {
    const val METADATA_ASSET = "build-metadata.json"
    const val DELTA_MANIFEST_ASSET = "delta-manifest.json"
    const val NIGHTLY_TAG_PREFIX = "nightly-"
    const val CI_TAG = "ci-build"
    const val CI_WORKFLOW = "android_ci.yml"
    const val CI_BRANCH = "master"
    const val CI_APK_ARTIFACT = "neri-apk"

    val json = Json { ignoreUnknownKeys = true }
}

@Serializable
internal data class GitHubRelease(
    @SerialName("tag_name") val tagName: String,
    val name: String? = null,
    val body: String? = null,
    @SerialName("html_url") val htmlUrl: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("published_at") val publishedAt: String? = null,
    val assets: List<GitHubReleaseAsset> = emptyList(),
    /** 经代理取得，说明文字可能被改过 */
    @Transient val relayed: Boolean = false
) {
    fun asset(name: String): GitHubReleaseAsset? = assets.firstOrNull { it.name == name }
}

@Serializable
internal data class GitHubReleaseAsset(
    val name: String,
    @SerialName("browser_download_url") val downloadUrl: String,
    val size: Long = 0,
    val id: Long = 0,
    /** 形如 sha256:… */
    val digest: String? = null,
    @Transient val apiUrl: String? = null
)

@Serializable
internal data class GitHubWorkflowRuns(
    @SerialName("workflow_runs") val runs: List<GitHubWorkflowRun> = emptyList()
)

@Serializable
internal data class GitHubWorkflowRun(
    val id: Long,
    @SerialName("head_sha") val headSha: String,
    @SerialName("run_number") val runNumber: Int,
    @SerialName("run_started_at") val runStartedAt: String? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("html_url") val htmlUrl: String,
    @SerialName("display_title") val title: String? = null
)

@Serializable
internal data class GitHubArtifacts(val artifacts: List<GitHubArtifact> = emptyList())

@Serializable
internal data class GitHubArtifact(val name: String, val expired: Boolean = false)

@Serializable
internal data class BuildMetadata(
    @SerialName("build_uuid") val buildUuid: String,
    @SerialName("build_timestamp") val buildTimestamp: Long,
    @SerialName("build_version") val buildVersion: String,
    @SerialName("target_sha") val targetSha: String = "",
    val artifacts: List<BuildArtifact> = emptyList()
)

@Serializable
internal data class BuildArtifact(
    val name: String,
    val abis: List<String> = emptyList(),
    val size: Long,
    val sha256: String
)

@Serializable
internal data class DeltaManifest(
    @SerialName("build_uuid") val buildUuid: String,
    val patches: List<DeltaManifestPatch> = emptyList()
)

@Serializable
internal data class DeltaManifestPatch(
    val name: String,
    val size: Long,
    val sha256: String,
    val from: DeltaManifestFile,
    val to: DeltaManifestFile
)

@Serializable
internal data class DeltaManifestFile(
    val name: String,
    val size: Long,
    val sha256: String
)
