[English](./global-download-manager_EN.md) | [中文](./global-download-manager.md)

# GlobalDownloadManager and its owners

`GlobalDownloadManager` is the download runtime facade. It exposes commands for downloads, cancellation, recovery, and catalog operations, along with flows for the UI. It creates the shared coroutine scopes, state owners, and collaborators. Public download requests, mobile-data interruption requests, and metadata-sync outcomes are top-level types in the same package.

## State owners

These types live in `manager/state/`.

| Facade reference | Type | Responsibility |
| --- | --- | --- |
| `startupRecoveryState` | `DownloadStartupRecoveryState` | Startup readiness, recovery mutexes, startup watchdog, in-process scheduling, and finalization snapshot |
| `batchPresentations` | `DownloadBatchPresentationRegistry` | Batch presentation, durable batch identities, and batch jobs |
| `downloadClear` | `DownloadClearState` | Clear presentation, settlement, and provider cleanup jobs |
| `downloadCancellation` | `DownloadCancellationState` | Cancellation markers, operation identity snapshots, convergence jobs, and replacement requests |
| `networkPolicy` | `DownloadNetworkPolicyState` | Traffic confirmations, mobile-data interruptions, and Wi-Fi policy generations and grants |
| `executionState` | `DownloadExecutionState` | Per-song execution locks, metadata concurrency, artifact leases, and manual retry priority |
| `progressCheckpoints` | `DownloadProgressCheckpointState` | Progress bindings, latest progress, and checkpoint write queue |
| `downloadedSongCatalog` | `DownloadedSongCatalogState` | Downloaded catalog and index, publication lock, revisions, and legacy preview markers |
| `catalogPersistence` | `DownloadCatalogPersistenceState` | Catalog delta persistence, delayed reconciliation, and fast-index writes |
| `catalogRefresh` | `DownloadCatalogRefreshState` | Catalog refresh state, follow-up refresh requests, and scan sequencing |
| `downloadedSongDeletes` | `DownloadedSongDeleteState` | Delete sessions, visibility, failure notices, and progress |
| `downloadedPlayback` | `DownloadedPlaybackRequestState` | Playback request generations and the current playback resolution job |
| `terminalTemporaryWriteCleanup` | `TerminalTemporaryWriteCleanupState` | Coalesced cleanup of unfinished temporary writes |
| Within state owners | `SingleFlightFlag` | Limits each guarded recovery or cleanup entry point to one in-flight run |

## Collaborators

| Type | Responsibility |
| --- | --- |
| `DownloadAdmission` | Admission tickets under the clear fence, the storage-mutation waiting queue, startup artifact recovery, and Wi-Fi policy checks |
| `DownloadBatchPresentation`, `DownloadBatchMemberPersistence` | Batch identities, preflight, member progress and terminal states, and member updates in Room |
| `DownloadBatchRequests`, `DownloadCancellationRecovery` | Request generations, direct-hit recovery settlement, cancellation snapshots, and isolation of replacement requests from old operations |
| `DownloadScheduling`, `DownloadRuntime` | Execution pump, startup watchdog, and finalization snapshots, plus song locks, cancellation settlement, fast-index updates, and optimistic catalog publication |
| `DownloadCatalogPublication`, `DeleteRecoveryCatalog` | Catalog publication, persistence, reconciliation, and visibility after delete recovery |
| `DownloadProgressController`, `DownloadProgressProjection` | Transfer progress, checkpoint writes and recovery, and attempt-aware progress overlays for the task list |
| `DownloadClearProgress`, `DownloadNetworkPolicyPause` | Clear progress persistence and restoration, plus pausing and waking Wi-Fi-bound tasks |
| `LegacyPreviewClips`, `DownloadRecoveryLease` | Legacy preview detection and transactional artifact claim and operation lease rebinding |
| `DownloadClearCoordinator`, `DownloadClearFence`, `DownloadClearArtifacts`, `DownloadClearRecovery` | Stop execution, settle clear requests, manage fences and temporary artifacts, and recover interrupted clears and full-library deletes |
| `DownloadCatalogDeletion`, `DownloadCatalogDeleteFiles`, `DownloadDeleteWaitingTasks` | Manage delete sessions and progress, verify and remove physical references, and persist downloads waiting for cleanup |
| `DownloadCatalogScan`, `DownloadCatalogMetadata`, `DownloadCatalogPlayback`, `DownloadCatalogArtifacts` | Refresh the catalog and fast index, sync metadata, resolve playback references, and manage artifact leases |
| `DownloadCoreCommit`, `DownloadCorePublicationRecovery`, `DownloadFinalization` | Commit audio and durable records, recover pending core publication, and finalize completed transfers under the directory lease |
| `DownloadEnrichment`, `DownloadFinalizedPublication`, `DownloadCommitArtifacts` | Add cover art and lyrics, validate and publish finalized downloads, and remove temporary writes and cancelled artifacts |

## Conventions

- The facade creates and shares state owners. Pass owners through constructors and reuse their locks, scopes, and flow instances.
- `GlobalDownloadManagerCatalogWiring` assembles the clear, catalog, and commit collaborators. `AudioDownloadManagerCollaboratorsWiring.kt` supplies the audio owners and initializes the playback coordinator on first use.
- Catalog deletion, playback, and metadata live under `manager/catalog/delete/`, `playback/`, and `metadata/`. Scans and metadata publication share the catalog state.
- Give a collaborator a small interface for calls back to the facade or to behavior that still lives in an extension. The corresponding `GlobalDownloadManager*Port.kt` implements it.
- Remaining extensions call the collaborators through internal references on the facade. Put stateless rules in top-level functions and write state through owner methods.
- Preserve operation order across catalog publication, Room transactions, download cancellation, and the clear fence. See the [download runtime README](../../modules/download/runtime/README.md#english) for the clear stages.
