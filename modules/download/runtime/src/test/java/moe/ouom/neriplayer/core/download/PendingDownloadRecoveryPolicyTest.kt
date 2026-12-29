package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.policy.PendingDownloadRecoverySummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingDownloadRecoveryPolicyTest {
    @Test
    fun `incomplete pending scan never allows migration`() {
        val summary = PendingDownloadRecoverySummary(
            leaseAcquired = true,
            initialScanComplete = false,
            pendingScanComplete = false
        )

        assertFalse(summary.isConverged)
    }

    @Test
    fun `remaining pending artifacts keep migration blocked`() {
        val summary = PendingDownloadRecoverySummary(
            leaseAcquired = true,
            initialScanComplete = true,
            pendingScanComplete = true,
            remainingArtifactCount = 1
        )

        assertFalse(summary.isConverged)
    }

    @Test
    fun `complete pending scan allows migration`() {
        val summary = PendingDownloadRecoverySummary(
            leaseAcquired = true,
            initialScanComplete = true,
            pendingScanComplete = true,
            failedAudioCount = 0
        )

        assertTrue(summary.isConverged)
    }

    @Test
    fun `metadata only pending evidence does not keep migration recovery open`() {
        val scan = PendingArtifactScanResult(
            count = 1,
            isComplete = true,
            migrationBlockingArtifactCount = 0,
            migrationMetadataOnlyArtifactCount = 1
        )
        val summary = PendingDownloadRecoverySummary(
            leaseAcquired = true,
            initialScanComplete = true,
            pendingScanComplete = scan.isComplete,
            remainingArtifactCount = scan.migrationBlockingArtifactCount
        )

        assertEquals(1, scan.migrationMetadataOnlyArtifactCount)
        assertTrue(summary.isConverged)
    }

    @Test
    fun `failed pending audio keeps migration blocked even when final scan is empty`() {
        val summary = PendingDownloadRecoverySummary(
            leaseAcquired = true,
            initialScanComplete = true,
            pendingScanComplete = true,
            failedAudioCount = 1,
            remainingArtifactCount = 0
        )

        assertFalse(summary.isConverged)
    }
}
