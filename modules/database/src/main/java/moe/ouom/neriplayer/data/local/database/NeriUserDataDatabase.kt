package moe.ouom.neriplayer.data.local.database

import android.app.Application
import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import moe.ouom.neriplayer.data.local.database.dao.LocalPlaylistDao
import moe.ouom.neriplayer.data.local.database.dao.PlayHistoryDao
import moe.ouom.neriplayer.data.local.database.dao.stats.PlaylistUsageDao
import moe.ouom.neriplayer.data.local.database.dao.stats.LocalPlaylistPlaybackDao
import moe.ouom.neriplayer.data.local.database.dao.stats.PlaybackStatsSnapshotDao
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatsSnapshotEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatsSnapshotTrackEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatsSnapshotBucketEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatsSnapshotCounterEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatsSnapshotDailyCounterEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatsSnapshotDeletedTrackEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatsSnapshotDeletedBucketEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatsPendingDeltaEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatsEventReceiptEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatHourEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackListeningIntervalEntity
import moe.ouom.neriplayer.data.local.database.migration.library.PlaybackListeningIntervalMigration
import moe.ouom.neriplayer.data.local.database.migration.library.PlaybackStatHourMigration
import moe.ouom.neriplayer.data.local.database.migration.library.PlaybackHourTotalsMigration
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackHourTotalsCodec
import androidx.room.TypeConverters
import moe.ouom.neriplayer.data.local.database.migration.library.PlaybackStatsPagedMigration
import moe.ouom.neriplayer.data.local.database.dao.stats.PlaybackStatsDao
import moe.ouom.neriplayer.data.local.database.dao.FavoritePlaylistDao
import moe.ouom.neriplayer.data.local.database.dao.stats.TrafficStatsDao
import moe.ouom.neriplayer.data.local.database.dao.SyncMetadataDao
import moe.ouom.neriplayer.data.local.database.dao.PlaybackQueueDao
import moe.ouom.neriplayer.data.local.database.dao.BiliVideoSkipDao
import moe.ouom.neriplayer.data.local.database.dao.CoverUrlMappingDao
import moe.ouom.neriplayer.data.local.database.dao.DownloadOperationDao
import moe.ouom.neriplayer.data.local.database.dao.DownloadBatchDao
import moe.ouom.neriplayer.data.local.database.dao.ManagedLibraryItemDao
import moe.ouom.neriplayer.data.local.database.dao.ManagedDownloadArtifactDao
import moe.ouom.neriplayer.data.local.database.dao.PlatformPlaylistCacheDao
import moe.ouom.neriplayer.data.local.database.dao.PlaylistSourceSyncDao
import moe.ouom.neriplayer.data.local.database.dao.TrackInsightDao
import moe.ouom.neriplayer.data.local.database.entity.FavoritePlaylistEntity
import moe.ouom.neriplayer.data.local.database.entity.FavoritePlaylistSongEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.TrafficStatsBucketEntity
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistEntity
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncConfigEntity
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncManagedTrackEntity
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncSourceEntity
import moe.ouom.neriplayer.data.local.database.entity.MigrationMetadataEntity
import moe.ouom.neriplayer.data.local.database.entity.PlayHistoryEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaylistUsageCounterShardEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaylistUsageEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.LocalPlaylistPlaybackBucketEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.LocalPlaylistPlaybackCounterShardEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.LocalPlaylistPlaybackStatEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatBucketEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatCounterShardEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatDailyCounterShardEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatEntity
import moe.ouom.neriplayer.data.local.database.entity.PlaylistMemberEntity
import moe.ouom.neriplayer.data.local.database.entity.PlaylistMemberTokenEntity
import moe.ouom.neriplayer.data.local.database.entity.SyncOutboxEntity
import moe.ouom.neriplayer.data.local.database.entity.SyncReplicaCheckpointEntity
import moe.ouom.neriplayer.data.local.database.entity.TrackEntity
import moe.ouom.neriplayer.data.local.database.entity.PlaybackQueueSongEntity
import moe.ouom.neriplayer.data.local.database.entity.PlaybackQueueStateEntity
import moe.ouom.neriplayer.data.local.database.entity.BiliVideoSkipDraftEntity
import moe.ouom.neriplayer.data.local.database.entity.BiliVideoSkipIntervalEntity
import moe.ouom.neriplayer.data.local.database.entity.BiliVideoSkipRuleEntity
import moe.ouom.neriplayer.data.local.database.entity.CoverUrlMappingEntity
import moe.ouom.neriplayer.data.local.database.entity.DownloadOperationEntity
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchEntity
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberEntity
import moe.ouom.neriplayer.data.local.database.entity.ManagedLibraryItemEntity
import moe.ouom.neriplayer.data.local.database.entity.PlatformPlaylistCacheEntity
import moe.ouom.neriplayer.data.local.database.entity.PlatformPlaylistCacheTrackArtistEntity
import moe.ouom.neriplayer.data.local.database.entity.PlatformPlaylistCacheTrackEntity
import moe.ouom.neriplayer.data.local.database.entity.TrackInsightEntity

import moe.ouom.neriplayer.data.local.database.migration.library.PlayHistoryMigration
import moe.ouom.neriplayer.data.local.database.migration.library.LyricSyncPersistenceMigration
import moe.ouom.neriplayer.data.local.database.migration.library.LocalSourceProvenanceMigration
import moe.ouom.neriplayer.data.local.database.migration.library.PlaylistUsageMigration
import moe.ouom.neriplayer.data.local.database.migration.library.LocalPlaylistPlaybackMigration
import moe.ouom.neriplayer.data.local.database.migration.library.PlaybackStatsMigration
import moe.ouom.neriplayer.data.local.database.migration.library.FavoritePlaylistMigration
import moe.ouom.neriplayer.data.local.database.migration.library.TrafficStatsMigration
import moe.ouom.neriplayer.data.local.database.migration.library.PlaybackQueueMigration
import moe.ouom.neriplayer.data.local.database.migration.library.PlaybackHeartbeatMigration
import moe.ouom.neriplayer.data.local.database.migration.platform.BiliVideoSkipMigration
import moe.ouom.neriplayer.data.local.database.migration.download.DownloadQueueMigration
import moe.ouom.neriplayer.data.local.database.migration.download.DownloadedSongCatalogMigration
import moe.ouom.neriplayer.data.local.database.migration.library.CoverUrlMappingMigration
import moe.ouom.neriplayer.data.local.database.migration.download.DownloadSnapshotMigration
import moe.ouom.neriplayer.data.local.database.migration.platform.PlatformPlaylistCacheMigration
import moe.ouom.neriplayer.data.local.database.migration.download.DownloadRomanizedLyricsMigration
import moe.ouom.neriplayer.data.local.database.migration.download.DownloadFinalizationMigration
import moe.ouom.neriplayer.data.local.database.migration.download.DownloadBatchMigration
import moe.ouom.neriplayer.data.local.database.migration.download.DownloadRecoveryCursorMigration
import moe.ouom.neriplayer.data.local.database.migration.library.TrackInsightMigration
import moe.ouom.neriplayer.data.local.database.migration.library.PlaylistSourceSyncMigration
import moe.ouom.neriplayer.data.local.database.migration.library.DownloadedSongSubtitleMigration
import moe.ouom.neriplayer.data.local.database.migration.library.SongSubtitleMigration

private const val NERI_USER_DATA_FINAL_VERSION = 29

@TypeConverters(PlaybackHourTotalsCodec::class)
@Database(
    entities = [
        LocalPlaylistEntity::class,
        TrackEntity::class,
        PlaylistMemberEntity::class,
        PlaylistMemberTokenEntity::class,
        SyncOutboxEntity::class,
        SyncReplicaCheckpointEntity::class,
        MigrationMetadataEntity::class,
        PlayHistoryEntity::class,
        PlaylistUsageEntity::class,
        PlaylistUsageCounterShardEntity::class,
        LocalPlaylistPlaybackStatEntity::class,
        LocalPlaylistPlaybackBucketEntity::class,
        LocalPlaylistPlaybackCounterShardEntity::class,
        PlaybackStatEntity::class,
        PlaybackStatsSnapshotEntity::class,
        PlaybackStatsSnapshotTrackEntity::class,
        PlaybackStatsSnapshotBucketEntity::class,
        PlaybackStatsSnapshotCounterEntity::class,
        PlaybackStatsSnapshotDailyCounterEntity::class,
        PlaybackStatsSnapshotDeletedTrackEntity::class,
        PlaybackStatsSnapshotDeletedBucketEntity::class,
        PlaybackStatsPendingDeltaEntity::class,
        PlaybackStatsEventReceiptEntity::class,
        PlaybackStatHourEntity::class,
        PlaybackListeningIntervalEntity::class,
        PlaybackStatBucketEntity::class,
        PlaybackStatCounterShardEntity::class,
        PlaybackStatDailyCounterShardEntity::class,
        FavoritePlaylistEntity::class,
        FavoritePlaylistSongEntity::class,
        TrafficStatsBucketEntity::class,
        PlaybackQueueStateEntity::class,
        PlaybackQueueSongEntity::class,
        BiliVideoSkipRuleEntity::class,
        BiliVideoSkipIntervalEntity::class,
        BiliVideoSkipDraftEntity::class,
        CoverUrlMappingEntity::class,
        TrackInsightEntity::class,
        DownloadOperationEntity::class,
        DownloadBatchEntity::class,
        DownloadBatchMemberEntity::class,
        ManagedLibraryItemEntity::class,
        PlatformPlaylistCacheEntity::class,
        PlatformPlaylistCacheTrackEntity::class,
        PlatformPlaylistCacheTrackArtistEntity::class,
        LocalPlaylistSyncConfigEntity::class,
        LocalPlaylistSyncSourceEntity::class,
        LocalPlaylistSyncManagedTrackEntity::class
    ],
    version = NERI_USER_DATA_FINAL_VERSION,
    exportSchema = true
)
abstract class NeriUserDataDatabase : RoomDatabase() {
    abstract fun localPlaylistDao(): LocalPlaylistDao

    abstract fun playHistoryDao(): PlayHistoryDao

    abstract fun playlistUsageDao(): PlaylistUsageDao

    abstract fun localPlaylistPlaybackDao(): LocalPlaylistPlaybackDao

    abstract fun playbackStatsDao(): PlaybackStatsDao

    abstract fun playbackStatsSnapshotDao(): PlaybackStatsSnapshotDao

    abstract fun favoritePlaylistDao(): FavoritePlaylistDao

    abstract fun trafficStatsDao(): TrafficStatsDao

    abstract fun syncMetadataDao(): SyncMetadataDao

    abstract fun playbackQueueDao(): PlaybackQueueDao

    abstract fun biliVideoSkipDao(): BiliVideoSkipDao

    abstract fun downloadOperationDao(): DownloadOperationDao
    abstract fun downloadBatchDao(): DownloadBatchDao

    abstract fun managedLibraryItemDao(): ManagedLibraryItemDao

    abstract fun coverUrlMappingDao(): CoverUrlMappingDao

    abstract fun trackInsightDao(): TrackInsightDao

    abstract fun managedDownloadArtifactDao(): ManagedDownloadArtifactDao

    abstract fun platformPlaylistCacheDao(): PlatformPlaylistCacheDao

    abstract fun playlistSourceSyncDao(): PlaylistSourceSyncDao

    companion object {
        const val DATABASE_NAME = "neri_user_data.db"

        @Volatile
        private var instance: NeriUserDataDatabase? = null

        fun getInstance(context: Context): NeriUserDataDatabase {
            return instance ?: synchronized(this) {
                instance ?: create(context.applicationContext).also { database ->
                    instance = database
                }
            }
        }

        /** 测试用：换成内存库等测试实例并返回旧实例，两边都不会被关闭；测试结束时传回旧实例还原 */
        @VisibleForTesting
        fun replaceForTest(database: NeriUserDataDatabase?): NeriUserDataDatabase? = synchronized(this) {
            instance.also { instance = database }
        }

        fun create(context: Context): NeriUserDataDatabase {
            checkMainProcess(context)
            val appContext = context.applicationContext
            when (val state = checkVersion(appContext).also { UserDatabaseEvents.report("User database file: $it") }) {
                DatabaseVersionState.Missing, is DatabaseVersionState.Compatible -> Unit
                is DatabaseVersionState.NewerThanApp -> throw DatabaseOpenException(
                    state,
                    "User database version ${state.found} is newer than supported version ${state.supported}; update the app to reopen preserved data"
                )
                is DatabaseVersionState.Unreadable -> throw DatabaseOpenException(
                    state,
                    "Cannot read user database version; preserving data for retry",
                    state.cause
                )
            }
            return Room.databaseBuilder(
                appContext,
                NeriUserDataDatabase::class.java,
                DATABASE_NAME
            ).addMigrations(*allMigrations().map(Migration::reported).toTypedArray())
                .addCallback(ReportedDatabaseOpen)
                .build()
        }

        /** 新版本只在这里登记，漏登会让旧版本用户升级时无法打开数据库 */
        fun allMigrations(): Array<Migration> = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12,
            MIGRATION_12_13,
            MIGRATION_13_14,
            MIGRATION_14_15,
            MIGRATION_15_FINAL,
            MIGRATION_16_17,
            MIGRATION_17_18,
            MIGRATION_18_19,
            MIGRATION_19_20,
            MIGRATION_20_21,
            MIGRATION_21_22,
            MIGRATION_22_23,
            MIGRATION_23_24,
            MIGRATION_24_25,
            MIGRATION_25_26,
            MIGRATION_26_27,
            MIGRATION_27_28,
            MIGRATION_28_29
        )

        private fun checkMainProcess(context: Context) {
            val expectedProcess = context.applicationInfo.processName
            val currentProcess = Application.getProcessName()
            check(currentProcess == expectedProcess) {
                "Neri user database may only be opened in the main process: " +
                    "current=$currentProcess expected=$expectedProcess"
            }
        }

        val MIGRATION_1_2: Migration = PlayHistoryMigration
        val MIGRATION_2_3: Migration = PlaylistUsageMigration
        val MIGRATION_3_4: Migration = LocalPlaylistPlaybackMigration
        val MIGRATION_4_5: Migration = PlaybackStatsMigration
        val MIGRATION_5_6: Migration = FavoritePlaylistMigration
        val MIGRATION_6_7: Migration = TrafficStatsMigration
        val MIGRATION_7_8: Migration = PlaybackQueueMigration
        val MIGRATION_8_9: Migration = BiliVideoSkipMigration
        val MIGRATION_9_10: Migration = DownloadQueueMigration
        val MIGRATION_10_11: Migration = DownloadedSongCatalogMigration
        val MIGRATION_11_12: Migration = CoverUrlMappingMigration
        val MIGRATION_12_13: Migration = DownloadSnapshotMigration
        val MIGRATION_13_14: Migration = PlatformPlaylistCacheMigration
        val MIGRATION_14_15: Migration = DownloadRomanizedLyricsMigration
        val MIGRATION_15_FINAL: Migration = DownloadFinalizationMigration
        val MIGRATION_16_17: Migration = DownloadBatchMigration
        val MIGRATION_17_18: Migration = DownloadRecoveryCursorMigration
        val MIGRATION_18_19: Migration = LyricSyncPersistenceMigration
        val MIGRATION_19_20: Migration = PlaybackStatsPagedMigration
        val MIGRATION_20_21: Migration = LocalSourceProvenanceMigration
        val MIGRATION_21_22: Migration = PlaybackStatHourMigration
        val MIGRATION_22_23: Migration = PlaybackListeningIntervalMigration
        val MIGRATION_23_24: Migration = PlaybackHourTotalsMigration
        val MIGRATION_24_25: Migration = TrackInsightMigration
        val MIGRATION_25_26: Migration = PlaybackHeartbeatMigration
        val MIGRATION_26_27: Migration = PlaylistSourceSyncMigration
        val MIGRATION_27_28: Migration = SongSubtitleMigration
        val MIGRATION_28_29: Migration = DownloadedSongSubtitleMigration

        const val FINAL_DB_VERSION = NERI_USER_DATA_FINAL_VERSION
    }
}
