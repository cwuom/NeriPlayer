package moe.ouom.neriplayer.data.sync.webdav

import moe.ouom.neriplayer.data.sync.dataset.disk.FileSyncPlaybackDatasetStore

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.data.sync.webdav/WebDavSyncManager
 * Updated: 2026/3/23
 */

import android.content.Context
import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.sync.SyncResult
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.data.sync.host.createWebDavSyncBackend
import moe.ouom.neriplayer.data.sync.host.SyncServiceInstance
import moe.ouom.neriplayer.data.sync.host.AndroidSyncLocalDataStore
import moe.ouom.neriplayer.data.sync.host.AndroidSyncMergeHost
import moe.ouom.neriplayer.data.sync.merge.engine.SyncDataMerger
import moe.ouom.neriplayer.data.sync.runtime.SyncSession
import java.io.File
import moe.ouom.neriplayer.data.sync.host.SyncProtocolUpgradeRepository
import moe.ouom.neriplayer.data.sync.host.verifyTargetSyncCompletion
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.sync.host.logSyncResult

class WebDavSyncManager private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val storage by lazy { SecureTokenStorage(appContext) }
    private val local by lazy { AndroidSyncLocalDataStore(appContext, storage) }
    private val protocolUpgrade = SyncProtocolUpgradeRepository(appContext)

    companion object {
        private const val TAG = "WebDavSyncManager"
        private val instance = SyncServiceInstance<WebDavSyncManager>()

        @VisibleForTesting
        internal fun replaceForTest(replacement: WebDavSyncManager?): WebDavSyncManager? =
            instance.replaceForTest(replacement)

        fun getInstance(context: Context): WebDavSyncManager =
            instance.get { WebDavSyncManager(context.applicationContext) }
    }

    suspend fun performSync(): Result<SyncResult> = executeSync(null)

    suspend fun performSync(triggerByAppStartup: Boolean): Result<SyncResult> = executeSync(null, triggerByAppStartup)

    suspend fun performSyncForTarget(targetId: String): Result<SyncResult> =
        verifyTargetSyncCompletion(executeSync(targetId), targetId) { target ->
            protocolUpgrade.versionFlow(target).first()
        }

    private suspend fun executeSync(expectedTargetId: String?, triggerByAppStartup: Boolean = false): Result<SyncResult> {
        val started = System.nanoTime()
        NPLogger.i(TAG, "WebDAV sync started: startup=$triggerByAppStartup")
        try {
            return executeSession(expectedTargetId, triggerByAppStartup).also { logSyncResult(TAG, it) }
        } finally {
            // 被取消时没有结果日志，只有这一行能说明同步停在了哪个时间点
            NPLogger.i(TAG, "WebDAV sync total: ${(System.nanoTime() - started) / 1_000_000L} ms, startup=$triggerByAppStartup")
        }
    }

    private suspend fun executeSession(expectedTargetId: String?, triggerByAppStartup: Boolean): Result<SyncResult> = protocolUpgrade.executeIfApproved {
        withContext(Dispatchers.IO) {
            val localizedContext = LanguageManager.applyLanguage(appContext)
            SyncSession(
                local = local,
                datasetStore = FileSyncPlaybackDatasetStore(File(appContext.cacheDir, "sync-v3/playback-staging")),
                merger = SyncDataMerger(AndroidSyncMergeHost(localizedContext, CoreCommonR.string.webdav_sync_success_detail)),
                noChangeMessage = localizedContext.getString(CoreCommonR.string.webdav_sync_no_change),
                initialUploadMessage = localizedContext.getString(CoreCommonR.string.sync_initial_uploaded),
                deferredMessage = localizedContext.getString(CoreCommonR.string.sync_local_changes_pending),
                inProgressError = { WebDavSyncInProgressException(localizedContext.getString(CoreCommonR.string.webdav_sync_in_progress)) }
            ).execute { createWebDavSyncBackend(appContext, expectedTargetId, triggerByAppStartup) }
        }
    }
}
