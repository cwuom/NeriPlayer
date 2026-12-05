package moe.ouom.neriplayer.core.download.storage

internal const val MANAGED_DOWNLOAD_STORAGE_TAG = "ManagedDownloadStorage"

internal const val LEGACY_DOWNLOAD_ROOT_PATH = "/storage/emulated/0/neriplayer-download"

internal const val LEGACY_DOWNLOAD_ROOT_RELATIVE_PATH = "neriplayer-download"

internal const val LOG_HOT_AUDIO_HITS = false

internal const val FAST_LYRICS_SLOW_LOG_MS = 120L

internal const val FAST_INDEX_MANIFEST_LOCK_SHARD = "__manifest__"

internal const val METADATA_SCAN_PARALLELISM = 4

internal val KNOWN_TRANSIENT_PENDING_ARTIFACT_STATES = setOf(
    "PENDING_QUEUE",
    "QUEUED",
    "DOWNLOADING",
    "VERIFYING",
    "RETRYABLE",
    "FAILED_RETRYABLE",
    "CANCELLED"
)

internal const val TERMINAL_TEMPORARY_WRITE_CLEANUP_MAX_REBASE_ATTEMPTS = 3
