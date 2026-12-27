package moe.ouom.neriplayer.data.local.database.migration

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistEntity
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncConfigEntity
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncManagedTrackEntity
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncSourceEntity
import moe.ouom.neriplayer.data.local.database.migration.library.PlaylistSourceSyncMigration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaylistSourceSyncMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `upgraded tables match a fresh install`() {
        val fresh = Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val tables = listOf(
            "local_playlist_sync_config",
            "local_playlist_sync_source",
            "local_playlist_sync_managed_track"
        )
        val expected = tables.associateWith { fresh.openHelper.writableDatabase.describeTable(it) }
        fresh.close()

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(null)
                .callback(object : SupportSQLiteOpenHelper.Callback(25) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        helper.use {
            PlaylistSourceSyncMigration.migrate(it.writableDatabase)
            tables.forEach { table ->
                assertEquals(
                    "Schema mismatch for $table",
                    expected[table],
                    it.writableDatabase.describeTable(table)
                )
            }
        }
    }

    @Test
    fun `replaceSnapshot on local playlists preserves sync configs and cascade deletes within sync tables`() = runTest {
        val db = Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val playlistDao = db.localPlaylistDao()
            val syncDao = db.playlistSourceSyncDao()

            val playlistId = 1001L
            playlistDao.insertPlaylists(
                listOf(
                    LocalPlaylistEntity(
                        playlistId = playlistId,
                        name = "Mix",
                        displayPosition = 0,
                        customCoverUrl = null,
                        modifiedAt = 1L,
                        songOrderVersion = 1,
                        isSystem = false
                    )
                )
            )
            syncDao.saveConfigAndSources(
                config = LocalPlaylistSyncConfigEntity(
                    playlistId = playlistId,
                    autoSyncEnabled = true,
                    lastSyncedAt = 10L,
                    updatedAt = 10L
                ),
                sources = listOf(
                    LocalPlaylistSyncSourceEntity(
                        playlistId = playlistId,
                        sourceKey = "netease:playlist:42",
                        sourceType = "NETEASE_PLAYLIST",
                        remoteId = 42L,
                        remoteSubId = 0L,
                        displayName = "NetEase",
                        coverUrl = null,
                        enabled = true,
                        sortOrder = 0,
                        lastSyncedAt = 10L,
                        lastSnapshotSignature = "sig",
                        lastTrackCount = 1,
                        lastStatus = "SUCCESS",
                        lastErrorMessage = null
                    )
                )
            )
            syncDao.upsertManagedTracks(
                listOf(
                    LocalPlaylistSyncManagedTrackEntity(
                        playlistId = playlistId,
                        sourceKey = "netease:playlist:42",
                        identityKey = "1|NeteaseA|",
                        state = "SYNCED",
                        membershipToken = "phone:7"
                    )
                )
            )

            // 全量替换 local_playlist 快照不应误删绑定配置
            playlistDao.replaceSnapshot(
                playlists = listOf(
                    LocalPlaylistEntity(
                        playlistId = playlistId,
                        name = "Mix",
                        displayPosition = 0,
                        customCoverUrl = null,
                        modifiedAt = 2L,
                        songOrderVersion = 1,
                        isSystem = false
                    )
                ),
                tracks = emptyList(),
                members = emptyList(),
                memberTokens = emptyList()
            )
            assertNotNull(syncDao.getConfig(playlistId))
            assertEquals("phone:7", syncDao.getManagedTracksForPlaylist(playlistId).single().membershipToken)

            // 删除 sync config 应级联清理 source 和 managed tracks
            syncDao.deleteConfig(playlistId)
            assertTrue(syncDao.getSourcesForPlaylist(playlistId).isEmpty())
            assertTrue(syncDao.getManagedTracksForPlaylist(playlistId).isEmpty())
        } finally {
            db.close()
        }
    }

    private fun SupportSQLiteDatabase.describeTable(table: String): List<String> = buildList {
        query("PRAGMA table_info($table)").use { rows ->
            while (rows.moveToNext()) {
                add("column ${rows.getString(1)} ${rows.getString(2)} notnull=${rows.getInt(3)} pk=${rows.getInt(5)}")
            }
        }
        query("PRAGMA index_list($table)").use { rows ->
            while (rows.moveToNext()) {
                val name = rows.getString(1)
                if (!name.startsWith("sqlite_autoindex_")) {
                    add("index $name unique=${rows.getInt(2)}")
                }
            }
        }
        query("PRAGMA foreign_key_list($table)").use { rows ->
            while (rows.moveToNext()) {
                add("fk ${rows.getString(2)} ${rows.getString(3)}->${rows.getString(4)} onDelete=${rows.getString(6)}")
            }
        }
    }.sorted()
}
