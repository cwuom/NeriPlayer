package moe.ouom.neriplayer.ui.screen.tab.settings.storage

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.local.storage.analyzeStorageUsage
import moe.ouom.neriplayer.data.model.storage.PlayerCacheClearEstimate
import moe.ouom.neriplayer.data.model.storage.StorageCacheClearOptions
import moe.ouom.neriplayer.data.model.storage.StorageUsageSummary
import moe.ouom.neriplayer.ui.screen.tab.settings.component.storage.StorageCacheDetailsContent
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.DownloadDirectoryProcessingPresentation
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.DownloadDirectorySettingsController
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.ManagedLibraryProcessingDetailsCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.settings.route.AppStorageSettingsActions
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** The cleanup sheet: whether it is open, what it is going to delete, and the deletion itself. */
@Stable
internal class SettingsStorageControls(
    val usage: SettingsStorageDetailsController,
    private val scope: CoroutineScope,
    private val clearCache: suspend (StorageCacheClearOptions) -> Unit,
    val estimateCacheClear: suspend (Int) -> PlayerCacheClearEstimate,
    val onOpenDetails: () -> Unit,
    options: MutableState<StorageCacheClearOptions> = mutableStateOf(StorageCacheClearOptions())
) {
    var cleanupVisible by mutableStateOf(false)
    var cleanupOptions by options
    var isClearing by mutableStateOf(false)
        private set

    fun clear(options: StorageCacheClearOptions) {
        if (isClearing) return
        isClearing = true
        scope.launch {
            try {
                clearCache(options)
                cleanupVisible = false
            } finally {
                isClearing = false
                usage.requestRefresh()
            }
        }
    }
}

@Composable
internal fun rememberSettingsStorageControls(
    actions: AppStorageSettingsActions,
    onOpenDetails: () -> Unit
): SettingsStorageControls {
    val usage = rememberSettingsStorageDetailsController(LocalContext.current)
    val scope = rememberStorageSafeScope()
    val currentActions by rememberUpdatedState(actions)
    val openDetails by rememberUpdatedState(onOpenDetails)
    val options = rememberCleanupOptions()
    val controls = remember(usage, scope, options) {
        SettingsStorageControls(
            usage = usage,
            scope = scope,
            clearCache = { currentActions.onClearCacheClick(it) },
            estimateCacheClear = { currentActions.estimateCacheClear(it) },
            onOpenDetails = {
                openDetails()
                usage.requestRefresh()
            },
            options = options
        )
    }
    LaunchedEffect(controls, controls.cleanupVisible) {
        if (controls.cleanupVisible) usage.requestRefresh()
    }
    return controls
}

/** What was ticked beyond the defaults survives the screen being recreated. */
@Composable
internal fun rememberCleanupOptions(): MutableState<StorageCacheClearOptions> =
    rememberSaveable(stateSaver = CleanupOptionsSaver) { mutableStateOf(StorageCacheClearOptions()) }

private val CleanupOptionsSaver = listSaver<StorageCacheClearOptions, Any>(
    save = { listOf(it.otherCache, it.localImportCache, it.retainRecentSongs) },
    restore = { (other, localImport, retained) ->
        StorageCacheClearOptions(
            otherCache = other as Boolean,
            localImportCache = localImport as Boolean,
            retainRecentSongs = retained as Int
        )
    }
)

internal interface DownloadDirectoryStoragePort {
    val currentSummary: String
    val permissionLost: Boolean
    val changeEnabled: Boolean
    val hasActiveDownloadOperations: Boolean
    val onPickRequested: () -> Unit
    val onResetRequested: () -> Unit
}

internal fun shouldShowSharedDownloadDirectoryProcessing(
    selectedPage: SettingsPage,
    presentation: DownloadDirectoryProcessingPresentation
): Boolean = selectedPage == SettingsPage.Downloads && presentation.usesSharedProcessing

internal fun LazyListScope.settingsStorageProcessingItem(
    selectedPage: SettingsPage,
    directory: DownloadDirectorySettingsController
) {
    if (!shouldShowSharedDownloadDirectoryProcessing(selectedPage, directory.processingPresentation)) return
    item(key = "${selectedPage.name}:processing") {
        ManagedLibraryProcessingDetailsCard(
            state = directory.libraryProcessing,
            migrationProgress = directory.migrationProgress
        )
    }
}

internal class SettingsStorageDetailsController(
    private val detailsState: MutableState<StorageUsageSummary>,
    private val loadingState: MutableState<Boolean>,
    private val scanRequestState: MutableIntState,
    private val analyze: suspend () -> StorageUsageSummary
) {
    val details: StorageUsageSummary get() = detailsState.value
    val isScanning: Boolean get() = loadingState.value
    var hasScanned by mutableStateOf(false)
        private set
    var scanFailed by mutableStateOf(false)
        private set
    val isWaitingForScan: Boolean get() = isScanning || (!hasScanned && !scanFailed)

    fun requestRefresh() {
        if (!isScanning) {
            scanFailed = false
            loadingState.value = true
            scanRequestState.intValue++
        }
    }

    fun requestIfDetailsPage(activePage: SettingsPage?) {
        val isStoragePage = activePage == SettingsPage.Storage ||
            activePage == SettingsPage.StorageCacheDetails
        if (isStoragePage && !hasScanned) {
            requestRefresh()
        }
    }

    suspend fun scanRequested() {
        if (scanRequestState.intValue == 0) return
        loadingState.value = true
        try {
            yield()
            detailsState.value = analyze()
            hasScanned = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w("SettingsStorage", "Storage usage scan failed", error)
            scanFailed = true
        } finally {
            loadingState.value = false
        }
    }
}

@Composable
internal fun rememberSettingsStorageDetailsController(
    context: Context
): SettingsStorageDetailsController {
    val detailsState = remember { mutableStateOf(StorageUsageSummary.Empty) }
    val loadingState = remember { mutableStateOf(false) }
    val scanRequestState = rememberSaveable { mutableIntStateOf(0) }
    val controller = remember(context, detailsState, loadingState, scanRequestState) {
        SettingsStorageDetailsController(
            detailsState = detailsState,
            loadingState = loadingState,
            scanRequestState = scanRequestState,
            analyze = {
                analyzeStorageUsage(
                    context,
                    additionalSongsProvider = {
                        PlayerManager.currentQueueFlow.value + listOfNotNull(PlayerManager.currentSongFlow.value)
                    }
                )
            }
        )
    }
    LaunchedEffect(scanRequestState.intValue) { controller.scanRequested() }
    return controller
}

internal fun LazyListScope.settingsStorageCacheDetailsItem(
    storageDetails: StorageUsageSummary,
    isScanning: Boolean,
    onRefresh: () -> Unit,
    onClearCache: () -> Unit,
    onOpenSystemSettingsFailed: (String) -> Unit,
    scanFailed: Boolean = false
) {
    item(key = "${SettingsPage.StorageCacheDetails.name}:content") {
        val context = LocalContext.current
        val failure = stringResource(CoreCommonR.string.storage_open_system_settings_failed)
        StorageCacheDetailsContent(
            storageDetails = storageDetails,
            isScanning = isScanning,
            onRefresh = onRefresh,
            onClearCache = onClearCache,
            onOpenSystemSettings = { openStorageSystemSettings(context) { onOpenSystemSettingsFailed(failure) } },
            scanFailed = scanFailed
        )
    }
}

internal fun openStorageSystemSettings(context: Context, onFailure: () -> Unit) {
    runCatching {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            "package:${context.packageName}".toUri()
        )
        context.startActivity(intent)
    }.onFailure { onFailure() }
}
