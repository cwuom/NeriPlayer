package moe.ouom.neriplayer.ui.screen.tab.settings.component.backup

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
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.component.backup/BackupSyncPreferenceSnapshot
 */

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.data.sync.store.preferences.PlayHistorySyncPreferences
import moe.ouom.neriplayer.data.sync.store.preferences.PlayHistoryUpdateMode
import moe.ouom.neriplayer.data.sync.store.secure.SyncStorageUnavailableException

internal data class BackupSyncPreferenceSnapshot(
    val playHistoryUpdateMode: PlayHistoryUpdateMode? = null,
    val dataSaverMode: Boolean? = null
)

internal sealed interface BackupSyncPreferenceLoad {
    val snapshot: BackupSyncPreferenceSnapshot

    data class Loaded(override val snapshot: BackupSyncPreferenceSnapshot) : BackupSyncPreferenceLoad
    data class Unavailable(override val snapshot: BackupSyncPreferenceSnapshot) : BackupSyncPreferenceLoad
}

internal fun loadBackupSyncPreferenceSnapshot(
    context: android.content.Context,
    needsPlayHistoryMode: Boolean,
    needsDataSaverMode: Boolean
): BackupSyncPreferenceLoad {
    var unavailable = false
    val mode = if (needsPlayHistoryMode) {
        try {
            val preferences = PlayHistorySyncPreferences(context.applicationContext)
            val snapshot = preferences.snapshot {
                SecureTokenStorage(context.applicationContext).getLegacyPlayHistoryUpdateModeName()
            }
            PlayHistoryUpdateMode.fromStoredName(snapshot.playHistoryUpdateMode)
        } catch (error: SyncStorageUnavailableException) {
            NPLogger.w("BackupSyncPreferences", "Play history sync mode unavailable", error)
            unavailable = true
            null
        }
    } else null
    val dataSaver = if (needsDataSaverMode) {
        try {
            SecureTokenStorage(context.applicationContext).isDataSaverMode()
        } catch (error: SyncStorageUnavailableException) {
            NPLogger.w("BackupSyncPreferences", "Sync data saver mode unavailable", error)
            unavailable = true
            null
        }
    } else null
    val snapshot = BackupSyncPreferenceSnapshot(playHistoryUpdateMode = mode, dataSaverMode = dataSaver)
    return if (unavailable) BackupSyncPreferenceLoad.Unavailable(snapshot) else BackupSyncPreferenceLoad.Loaded(snapshot)
}
