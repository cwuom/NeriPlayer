package moe.ouom.neriplayer.core.download.artifact

import java.io.File
import moe.ouom.neriplayer.core.download.downloadManagerWorkflowBody
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagedDownloadArtifactSourceRootContractTest {
    @Test
    fun `core commit accepts the durable source root identity`() {
        val source = readSource(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/artifact/" +
                "ManagedDownloadArtifactCoordinator.kt"
        )
        val body = source.substringAfter(
            "suspend fun markCoreCommitted("
        ).substringBefore("suspend fun markAssetsEnriching(")

        assertTrue(body.contains("rootKeyOverride: String? = null"))
        assertTrue(body.contains("rootKeyOverride"))
        assertTrue(source.substringAfter("suspend fun commitStoredAudio(").contains("currentSnapshotRootKey"))
    }

    @Test
    fun `pending recovery derives source identity before updating artifact`() {
        val source = readSource(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/" +
                "GlobalDownloadManager.kt"
        )
        val body = downloadManagerWorkflowBody(source, "recoverPendingAudioWritesFromRoot")
        val commitIndex = body.indexOf(
            "managedDownloadArtifactCoordinator.markCoreCommitted("
        )

        assertTrue(body.contains("snapshotRootKeyForOperation("))
        assertTrue(commitIndex >= 0)
        assertTrue(
            body.substring(commitIndex).contains(
                "rootKeyOverride = sourceArtifactRootKey"
            )
        )
        assertTrue(
            body.contains(
                "sourceArtifactRootKey == null"
            )
        )
    }

    @Test
    fun `source identity uses the requested directory instead of current settings`() {
        val source = readSource(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/" +
                "ManagedDownloadStorage.kt"
        )
        val body = methodBody(source, "snapshotRootKeyForOperation")

        assertTrue(body.contains("directoryUri = directoryUri"))
        assertTrue(body.contains("useDefaultRootWhenDirectoryUriMissing"))
        assertTrue(body.contains("rootKeyForResolvedRoot(root)"))
    }

    private fun readSource(relativePath: String): String {
        var directory = File(System.getProperty("user.dir") ?: ".")
        repeat(6) {
            val candidate = File(directory, relativePath)
            if (candidate.isFile) return moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.resolve(candidate).readText()
            directory = directory.parentFile ?: return@repeat
        }
        error("project source file not found: $relativePath")
    }

    private fun methodBody(source: String, methodName: String): String =
        moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.functionBody(
            source = source,
            methodName = methodName
        )
}
