package moe.ouom.neriplayer.ui.viewmodel

import android.content.res.Resources
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.sync.archive.budget.SyncArchiveCapacityException
import moe.ouom.neriplayer.data.model.sync.ConflictResolution
import moe.ouom.neriplayer.data.model.sync.ConflictType
import moe.ouom.neriplayer.data.model.sync.SyncConflict
import moe.ouom.neriplayer.data.model.sync.SyncResult
import moe.ouom.neriplayer.data.model.sync.SyncResultMessage
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock

class SyncFeedbackLocaleTest {
    @Test
    fun `completed sync feedback resolves its semantic result after a language switch`() {
        val result = SyncResult(true, "上次语言的消息", messageKind = SyncResultMessage.NO_CHANGE)
        val text = syncResultText(result, webDav = false)

        assertEquals("同步成功", text.resolve(resources("同步成功")))
        assertEquals("Sync successful", text.resolve(resources("Sync successful")))
    }

    @Test
    fun `both providers show the first unresolved pair and number of outstanding decisions`() {
        val rename = SyncConflict(ConflictType.PLAYLIST_RENAMED_BOTH_SIDES, 4, "A", "A / B",
            ConflictResolution.MANUAL_REQUIRED, "B")
        val result = SyncResult(true, "merged", conflicts = listOf(
            rename.copy(resolution = ConflictResolution.LOCAL_WINS), rename, rename.copy(playlistId = 5)
        ), messageKind = SyncResultMessage.MERGED)
        val expected = feedbackText(CoreCommonR.string.sync_playlist_rename_pending, 2, "A", "B")
        assertEquals(expected, syncResultText(result, webDav = false))
        assertEquals(expected, syncResultText(result, webDav = true))
    }

    @Test
    fun `a device that still misses the merged data is told so before a rename decision`() {
        val rename = SyncConflict(ConflictType.PLAYLIST_RENAMED_BOTH_SIDES, 4, "A", "A / B",
            ConflictResolution.MANUAL_REQUIRED, "B")
        val result = SyncResult(true, "pending", conflicts = listOf(rename), messageKind = SyncResultMessage.LOCAL_CHANGES_PENDING)
        val expected = feedbackText(CoreCommonR.string.sync_local_changes_pending)
        assertEquals(expected, syncResultText(result, webDav = false))
        assertEquals(expected, syncResultText(result, webDav = true))
    }

    @Test
    fun `a capacity failure explains itself instead of showing the internal error`() {
        assertEquals(feedbackText(CoreCommonR.string.sync_capacity_exceeded),
            syncFailureText(SyncArchiveCapacityException("internal"), CoreCommonR.string.github_sync_failed_message))
    }

    private fun resources(value: String): Resources = mock(Resources::class.java) { invocation ->
        if (invocation.method.name == "getString" &&
            invocation.arguments[0] == CoreCommonR.string.github_sync_no_change
        ) value else null
    }
}
