package moe.ouom.neriplayer.data.settings.bootstrap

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
 * File: moe.ouom.neriplayer.data.settings/BootstrapSettingsSnapshot
 * Updated: 2026/4/5
 */

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.settings.playback.sanitized
import moe.ouom.neriplayer.data.model.settings.bootstrap.BootstrapSettingsSnapshot
import moe.ouom.neriplayer.data.settings.SettingsKeys
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.dataStore
import moe.ouom.neriplayer.data.settings.set
import moe.ouom.neriplayer.data.settings.valueOf
import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import androidx.core.content.edit
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.core.download.policy.settings.normalizeDownloadFileNameTemplate
import moe.ouom.neriplayer.data.model.settings.download.DEFAULT_DOWNLOAD_PARALLELISM
import moe.ouom.neriplayer.core.download.policy.settings.normalizeDownloadParallelism
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "BootstrapSettings"
private const val BOOTSTRAP_SNAPSHOT_PREFS = "bootstrap_settings_snapshot"
private const val BOOTSTRAP_SNAPSHOT_READY_KEY = "ready"
private const val BOOTSTRAP_BYPASS_PROXY_KEY = "bypass_proxy"
private const val BOOTSTRAP_YOUTUBE_ENABLED_KEY = "youtube_enabled"
private const val BOOTSTRAP_PREFER_HIGH_REFRESH_RATE_KEY = "prefer_high_refresh_rate"
private const val BOOTSTRAP_DOWNLOAD_DIRECTORY_URI_KEY = "download_directory_uri"
private const val BOOTSTRAP_DOWNLOAD_DIRECTORY_LABEL_KEY = "download_directory_label"
private const val BOOTSTRAP_DOWNLOAD_FILE_NAME_TEMPLATE_KEY = "download_file_name_template"
private const val BOOTSTRAP_DOWNLOAD_FOLLOW_PLAYBACK_AUDIO_QUALITY_KEY =
    "download_follow_playback_audio_quality"
private const val BOOTSTRAP_DOWNLOAD_PARALLELISM_KEY = "download_parallelism"
private val bootstrapSnapshotWarmupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private val bootstrapSnapshotWarmupRunning = AtomicBoolean(false)
private val bootstrapSnapshotPersistenceLock = Any()
private val bootstrapSnapshotRefreshMutex = Mutex()

fun readBootstrapSettingsSnapshotSync(context: Context): BootstrapSettingsSnapshot {
    readCachedBootstrapSettingsSnapshot(context)?.let { snapshot ->
        if (hasCompleteBootstrapSettingsSnapshot(context)) {
            return snapshot
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            warmBootstrapSettingsSnapshot(context)
            return snapshot
        }
    }

    if (Looper.myLooper() == Looper.getMainLooper()) {
        NPLogger.i(TAG, "No cached bootstrap settings yet, using default proxy, YouTube and download settings until they load")
        warmBootstrapSettingsSnapshot(context)
        return BootstrapSettingsSnapshot()
    }

    return runCatching {
        runBlocking {
            synchronizeBootstrapSettingsSnapshot(context)
        }
    }.logFailure(TAG) { "Failed to load bootstrap settings, using defaults" }.getOrElse {
        BootstrapSettingsSnapshot()
    }
}

fun warmBootstrapSettingsSnapshot(context: Context) {
    if (!bootstrapSnapshotWarmupRunning.compareAndSet(false, true)) return
    val appContext = context.applicationContext
    bootstrapSnapshotWarmupScope.launch {
        try {
            val snapshot = appContext.dataStore.data.first().toBootstrapSettingsSnapshot()
            persistWarmedBootstrapSettingsSnapshot(appContext, snapshot)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            // a later caller can retry after a transient DataStore failure
            NPLogger.w(TAG, "Failed to warm bootstrap settings, startup keeps using the cached or default values", error)
        } finally {
            bootstrapSnapshotWarmupRunning.set(false)
        }
    }
}

internal fun persistWarmedBootstrapSettingsSnapshot(
    context: Context,
    snapshot: BootstrapSettingsSnapshot
): Boolean {
    return synchronized(bootstrapSnapshotPersistenceLock) {
        if (hasCompleteBootstrapSettingsSnapshot(context)) {
            false
        } else {
            persistBootstrapSettingsSnapshot(context, snapshot)
            true
        }
    }
}

/** 在同一个锁内读取并发布当前设置，延迟恢复的写入者也会拿到最新值 */
suspend fun synchronizeBootstrapSettingsSnapshot(context: Context): BootstrapSettingsSnapshot =
    bootstrapSnapshotRefreshMutex.withLock {
        val snapshot = context.dataStore.data.first().toBootstrapSettingsSnapshot()
        persistBootstrapSettingsSnapshot(context, snapshot)
        snapshot
    }

fun persistBootstrapSettingsSnapshot(
    context: Context,
    snapshot: BootstrapSettingsSnapshot
) {
    synchronized(bootstrapSnapshotPersistenceLock) {
        val normalizedSnapshot = snapshot.sanitized()
        val matchesCache = runCatching {
            hasCompleteBootstrapSettingsSnapshot(context) &&
                readCachedBootstrapSettingsSnapshot(context) == normalizedSnapshot
        }.getOrDefault(false)
        if (matchesCache) return@synchronized
        context.getSharedPreferences(BOOTSTRAP_SNAPSHOT_PREFS, Context.MODE_PRIVATE)
            .edit {
                putBoolean(BOOTSTRAP_SNAPSHOT_READY_KEY, true)
                    .putBoolean(BOOTSTRAP_BYPASS_PROXY_KEY, normalizedSnapshot.bypassProxy)
                    .putString(AutoSettingsSchema.network.proxyEndpoint.key, normalizedSnapshot.proxyEndpoint)
                    .putString(AutoSettingsSchema.network.dohEndpoint.key, normalizedSnapshot.dohEndpoint)
                    .putBoolean(BOOTSTRAP_YOUTUBE_ENABLED_KEY, normalizedSnapshot.youtubeEnabled)
                    .putBoolean(AutoSettingsSchema.general.localOnlyMode.key, normalizedSnapshot.localOnlyMode)
                    .putBoolean(
                        BOOTSTRAP_PREFER_HIGH_REFRESH_RATE_KEY,
                        normalizedSnapshot.preferHighRefreshRate
                    )
                    .putString(
                        BOOTSTRAP_DOWNLOAD_DIRECTORY_URI_KEY,
                        normalizedSnapshot.downloadDirectoryUri
                    )
                    .putString(
                        BOOTSTRAP_DOWNLOAD_DIRECTORY_LABEL_KEY,
                        normalizedSnapshot.downloadDirectoryLabel
                    )
                    .putString(
                        BOOTSTRAP_DOWNLOAD_FILE_NAME_TEMPLATE_KEY,
                        normalizedSnapshot.downloadFileNameTemplate
                    )
                    .putBoolean(
                        BOOTSTRAP_DOWNLOAD_FOLLOW_PLAYBACK_AUDIO_QUALITY_KEY,
                        normalizedSnapshot.downloadFollowPlaybackAudioQuality
                    )
                    .putInt(
                        BOOTSTRAP_DOWNLOAD_PARALLELISM_KEY,
                        normalizedSnapshot.downloadParallelism
                    )
            }
    }
}

internal fun updateBootstrapDownloadFollowPlaybackAudioQuality(
    context: Context,
    followsPlaybackQuality: Boolean
) {
    val preferences = context.applicationContext.getSharedPreferences(
        BOOTSTRAP_SNAPSHOT_PREFS,
        Context.MODE_PRIVATE
    )
    if (!preferences.getBoolean(BOOTSTRAP_SNAPSHOT_READY_KEY, false)) {
        return
    }
    preferences.edit {
        putBoolean(
            BOOTSTRAP_DOWNLOAD_FOLLOW_PLAYBACK_AUDIO_QUALITY_KEY,
            followsPlaybackQuality
        )
    }
}

fun Preferences.toBootstrapSettingsSnapshot(): BootstrapSettingsSnapshot {
    return BootstrapSettingsSnapshot(
        bypassProxy = this[SettingsKeys.BYPASS_PROXY] ?: true,
        proxyEndpoint = valueOf(AutoSettingsSchema.network.proxyEndpoint),
        dohEndpoint = valueOf(AutoSettingsSchema.network.dohEndpoint),
        youtubeEnabled = (this[SettingsKeys.YOUTUBE_ENABLED] ?: true) && this[SettingsKeys.LOCAL_ONLY_MODE] != true,
        localOnlyMode = this[SettingsKeys.LOCAL_ONLY_MODE] == true,
        preferHighRefreshRate = valueOf(AutoSettingsSchema.general.preferHighRefreshRate),
        downloadDirectoryUri = this[SettingsKeys.DOWNLOAD_DIRECTORY_URI],
        downloadDirectoryLabel = this[SettingsKeys.DOWNLOAD_DIRECTORY_LABEL],
        downloadFileNameTemplate = this[SettingsKeys.DOWNLOAD_FILE_NAME_TEMPLATE],
        downloadFollowPlaybackAudioQuality = valueOf(
            AutoSettingsSchema.download.downloadFollowPlaybackAudioQuality
        ),
        downloadParallelism = valueOf(AutoSettingsSchema.download.downloadParallelism)
    ).sanitized()
}

fun readBootstrapDownloadParallelism(context: Context): Int? {
    val preferences = context.applicationContext.getSharedPreferences(
        BOOTSTRAP_SNAPSHOT_PREFS,
        Context.MODE_PRIVATE
    )
    return readCachedBootstrapDownloadParallelism(preferences)
}

private fun hasCompleteBootstrapSettingsSnapshot(context: Context): Boolean {
    val preferences = context.applicationContext.getSharedPreferences(
        BOOTSTRAP_SNAPSHOT_PREFS,
        Context.MODE_PRIVATE
    )
    return preferences.contains(BOOTSTRAP_DOWNLOAD_FOLLOW_PLAYBACK_AUDIO_QUALITY_KEY) &&
        readCachedBootstrapDownloadParallelism(preferences) != null
}

private fun readCachedBootstrapDownloadParallelism(preferences: SharedPreferences): Int? {
    if (!preferences.getBoolean(BOOTSTRAP_SNAPSHOT_READY_KEY, false) ||
        !preferences.contains(BOOTSTRAP_DOWNLOAD_PARALLELISM_KEY)
    ) {
        return null
    }
    return runCatching {
        normalizeDownloadParallelism(
            preferences.getInt(
                BOOTSTRAP_DOWNLOAD_PARALLELISM_KEY,
                DEFAULT_DOWNLOAD_PARALLELISM
            )
        )
    }.getOrNull()
}

private fun readCachedBootstrapSettingsSnapshot(context: Context): BootstrapSettingsSnapshot? {
    val prefs = context.getSharedPreferences(BOOTSTRAP_SNAPSHOT_PREFS, Context.MODE_PRIVATE)
    if (!prefs.getBoolean(BOOTSTRAP_SNAPSHOT_READY_KEY, false)) {
        return null
    }
    val downloadParallelism = readCachedBootstrapDownloadParallelism(prefs)
        ?: DEFAULT_DOWNLOAD_PARALLELISM
    return BootstrapSettingsSnapshot(
        bypassProxy = prefs.getBoolean(BOOTSTRAP_BYPASS_PROXY_KEY, true),
        proxyEndpoint = prefs.getString(AutoSettingsSchema.network.proxyEndpoint.key, "").orEmpty(),
        dohEndpoint = prefs.getString(AutoSettingsSchema.network.dohEndpoint.key, "").orEmpty(),
        youtubeEnabled = prefs.getBoolean(BOOTSTRAP_YOUTUBE_ENABLED_KEY, true),
        localOnlyMode = prefs.getBoolean(AutoSettingsSchema.general.localOnlyMode.key, false),
        preferHighRefreshRate = prefs.getBoolean(
            BOOTSTRAP_PREFER_HIGH_REFRESH_RATE_KEY,
            BootstrapSettingsSnapshot().preferHighRefreshRate
        ),
        downloadDirectoryUri = prefs.getString(BOOTSTRAP_DOWNLOAD_DIRECTORY_URI_KEY, null),
        downloadDirectoryLabel = prefs.getString(BOOTSTRAP_DOWNLOAD_DIRECTORY_LABEL_KEY, null),
        downloadFileNameTemplate = prefs.getString(BOOTSTRAP_DOWNLOAD_FILE_NAME_TEMPLATE_KEY, null),
        downloadFollowPlaybackAudioQuality = prefs.getBoolean(
            BOOTSTRAP_DOWNLOAD_FOLLOW_PLAYBACK_AUDIO_QUALITY_KEY,
            true
        ),
        downloadParallelism = downloadParallelism
    ).sanitized()
}

fun BootstrapSettingsSnapshot.sanitized(): BootstrapSettingsSnapshot {
    return copy(
        downloadDirectoryUri = downloadDirectoryUri?.takeIf { it.isNotBlank() },
        downloadDirectoryLabel = downloadDirectoryLabel?.takeIf { it.isNotBlank() },
        downloadFileNameTemplate = normalizeDownloadFileNameTemplate(downloadFileNameTemplate),
        downloadParallelism = normalizeDownloadParallelism(downloadParallelism)
    )
}
