package moe.ouom.neriplayer.data.config

import moe.ouom.neriplayer.data.model.config.AppConfigBackup
import moe.ouom.neriplayer.data.model.config.CONFIG_FORMAT_VERSION
import moe.ouom.neriplayer.data.model.config.CONFIG_KIND
import moe.ouom.neriplayer.data.model.config.GitHubSyncConfigSnapshot
import moe.ouom.neriplayer.data.model.config.LanguageConfigSnapshot
import moe.ouom.neriplayer.data.model.config.ListenTogetherConfigSnapshot
import moe.ouom.neriplayer.data.model.config.NeteaseAccountConfigSnapshot
import moe.ouom.neriplayer.data.model.config.SavedCookieConfigSnapshot
import moe.ouom.neriplayer.data.model.config.SyncPreferencesConfigSnapshot
import moe.ouom.neriplayer.data.model.config.TypedPreferenceSnapshot
import moe.ouom.neriplayer.data.model.config.WebDavSyncConfigSnapshot
import moe.ouom.neriplayer.data.model.config.YouTubeAuthConfigSnapshot

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class AppConfigBackupCodecTest {
    @Test
    fun `download directory is retained when a persisted provider is temporarily unavailable`() {
        assertFalse(shouldClearImportedDownloadDirectory(PersistedTreeAccess.Accessible))
        assertFalse(shouldClearImportedDownloadDirectory(PersistedTreeAccess.PermissionLost))
        assertFalse(shouldClearImportedDownloadDirectory(PersistedTreeAccess.ProviderFailure))
        assertTrue(shouldWarnImportedDownloadDirectory(PersistedTreeAccess.PermissionLost))
        assertTrue(shouldWarnImportedDownloadDirectory(PersistedTreeAccess.ProviderFailure))
    }

    @Test
    fun `download directory is cleared only without a grant or after confirmed missing`() {
        assertTrue(shouldClearImportedDownloadDirectory(PersistedTreeAccess.NoPersistedPermission))
        assertTrue(shouldClearImportedDownloadDirectory(PersistedTreeAccess.Missing))
    }

    @Test
    fun `codec round trip keeps config payload stable`() {
        val payload = AppConfigBackup(
            formatVersion = 1,
            exportedAt = 1_717_171_717L,
            settings = TypedPreferenceSnapshot(
                booleans = linkedMapOf("dynamic_color" to false),
                floats = linkedMapOf("lyric_font_scale" to 1.15f),
                ints = linkedMapOf("playback_loudness_gain_mb" to 120),
                longs = linkedMapOf("cloud_music_lyric_default_offset_ms" to -1000L),
                strings = linkedMapOf("audio_quality" to "lossless")
            ),
            listenTogether = ListenTogetherConfigSnapshot(
                workerBaseUrl = "https://worker.example",
                workerBaseUrlInput = "worker.example",
                userUuid = "uuid-1",
                nickname = "Neri",
                allowMemberControl = false,
                autoPauseOnMemberChange = false,
                shareAudioLinks = false
            ),
            language = LanguageConfigSnapshot(code = "en"),
            neteaseAuth = SavedCookieConfigSnapshot(
                cookies = linkedMapOf("MUSIC_U" to "cookie"),
                savedAt = 123L
            ),
            biliAuth = SavedCookieConfigSnapshot(
                cookies = linkedMapOf("SESSDATA" to "cookie"),
                savedAt = 456L
            ),
            youTubeAuth = YouTubeAuthConfigSnapshot(
                cookieHeader = "SID=1",
                cookies = linkedMapOf("SID" to "1"),
                authorization = "Bearer token",
                xGoogAuthUser = "0",
                origin = "https://music.youtube.com",
                userAgent = "ua",
                savedAt = 789L
            ),
            gitHubSync = GitHubSyncConfigSnapshot(
                token = "ghp_token",
                repoOwner = "owner",
                repoName = "repo",
                autoSyncEnabled = true,
                playHistoryUpdateMode = "BATCHED",
                dataSaverMode = false
            ),
            webDavSync = WebDavSyncConfigSnapshot(
                serverUrl = "https://dav.example",
                basePath = "backup",
                username = "user",
                password = "pass",
                autoSyncEnabled = true
            ),
            syncPreferences = SyncPreferencesConfigSnapshot(
                playHistoryUpdateMode = "EVERY_30_MINUTES"
            )
        )

        val encoded = AppConfigBackupCodec.encode(payload)
        val decoded = AppConfigBackupCodec.decode(encoded)

        assertEquals(payload, decoded)
    }

    @Test
    fun `generated filename uses config prefix and json suffix`() {
        val fileName = AppConfigBackupCodec.generateFileName(0L)

        assertTrue(fileName.startsWith("neriplayer_config_"))
        assertTrue(fileName.endsWith(".json"))
    }

    @Test
    fun `settings backup name uses plain digits when the phone language has its own digits`() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            val fileName = AppConfigBackupCodec.generateFileName(0L)

            assertTrue(fileName, Regex("neriplayer_config_[0-9]{4}-[0-9]{2}-[0-9]{2}_[0-9]{2}-[0-9]{2}-[0-9]{2}\\.json").matches(fileName))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `decode rejects unrelated json without config marker`() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            AppConfigBackupCodec.decode("""{"hello":"world"}""")
        }

        assertTrue(error.message.orEmpty().contains("NeriPlayer config"))
    }

    @Test
    fun `decode rejects config marker without restorable sections`() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            AppConfigBackupCodec.decode(
                """
                {
                  "kind": "moe.ouom.neriplayer.config",
                  "formatVersion": 1,
                  "exportedAt": 1717171717
                }
                """.trimIndent()
            )
        }

        assertTrue(error.message.orEmpty().contains("no restorable content"))
    }

    @Test
    fun `decode for import reports raw top level sections`() {
        val decoded = AppConfigBackupCodec.decodeForImport(
            """
            {
              "kind": "moe.ouom.neriplayer.config",
              "formatVersion": 1,
              "settings": {
                "booleans": {
                  "dynamic_color": false
                }
              }
            }
            """.trimIndent()
        )

        assertTrue(decoded.sections.settings)
        assertFalse(decoded.sections.listenTogether)
        assertFalse(decoded.sections.neteaseAuth)
        assertEquals(false, decoded.payload.settings.booleans["dynamic_color"])
    }

    @Test
    fun `decode for import requires the config kind and a supported numeric format`() {
        fun failure(json: String) =
            assertThrows(IllegalArgumentException::class.java) { AppConfigBackupCodec.decodeForImport(json) }.message
        val settings = "\"settings\":{}"

        assertEquals("Not a NeriPlayer config backup", failure("[]"))
        assertEquals("Not a NeriPlayer config backup", failure("""{"kind":"other","formatVersion":1,$settings}"""))
        assertEquals("Not a NeriPlayer config backup", failure("""{"kind":"$CONFIG_KIND",$settings}"""))
        assertEquals("Not a NeriPlayer config backup", failure("""{"kind":"$CONFIG_KIND","formatVersion":"x",$settings}"""))
        assertEquals("Unsupported config backup format: 0", failure("""{"kind":"$CONFIG_KIND","formatVersion":0,$settings}"""))
        assertEquals(
            "Unsupported config backup format: ${CONFIG_FORMAT_VERSION + 1}",
            failure("""{"kind":"$CONFIG_KIND","formatVersion":${CONFIG_FORMAT_VERSION + 1},$settings}""")
        )
    }

    @Test
    fun `any single section makes a backup restorable`() {
        val none = AppConfigBackupSections(false, false, false, false, false, false, false, false, false)
        val single = listOf<(AppConfigBackupSections) -> AppConfigBackupSections>(
            { it.copy(settings = true) },
            { it.copy(listenTogether = true) },
            { it.copy(language = true) },
            { it.copy(neteaseAuth = true) },
            { it.copy(biliAuth = true) },
            { it.copy(youTubeAuth = true) },
            { it.copy(gitHubSync = true) },
            { it.copy(webDavSync = true) },
            { it.copy(syncPreferences = true) }
        ).map { it(none) }

        assertFalse(none.hasAnySection())
        assertEquals(List(9) { true }, single.map { it.hasAnySection() })
        assertEquals(List(6) { false } + List(3) { true }, single.map { it.hasSyncSection })
    }

    @Test
    fun `missing auto sync fields default to enabled when decoding older backups`() {
        val payload = AppConfigBackup(
            formatVersion = 1,
            exportedAt = 1_717_171_717L,
            listenTogether = ListenTogetherConfigSnapshot(
                workerBaseUrl = "https://worker.example",
                workerBaseUrlInput = "worker.example",
                userUuid = "uuid-1",
                nickname = "Neri",
                allowMemberControl = false,
                autoPauseOnMemberChange = false,
                shareAudioLinks = false
            ),
            neteaseAuth = SavedCookieConfigSnapshot(cookies = linkedMapOf("MUSIC_U" to "cookie")),
            biliAuth = SavedCookieConfigSnapshot(cookies = linkedMapOf("SESSDATA" to "cookie")),
            youTubeAuth = YouTubeAuthConfigSnapshot(cookieHeader = "SID=1")
        )

        val legacyJson = AppConfigBackupCodec.encode(payload.copy(
            gitHubSync = GitHubSyncConfigSnapshot(
                token = "ghp_token",
                repoOwner = "owner",
                repoName = "repo",
                autoSyncEnabled = true,
                playHistoryUpdateMode = "BATCHED",
                dataSaverMode = false
            ),
            webDavSync = WebDavSyncConfigSnapshot(
                serverUrl = "https://dav.example",
                basePath = "backup",
                username = "user",
                password = "pass",
                autoSyncEnabled = true
            )
        ))
            .replace(",\"autoSyncEnabled\":true,\"playHistoryUpdateMode\":\"BATCHED\"", "")
            .replace(",\"autoSyncEnabled\":true}", "}")

        val decoded = AppConfigBackupCodec.decode(legacyJson)

        assertTrue(decoded.gitHubSync.autoSyncEnabled)
        assertTrue(decoded.webDavSync.autoSyncEnabled)
    }

    @Test
    fun `multi account netease snapshot roundtrips and legacy snapshots keep empty accounts`() {
        val payload = AppConfigBackup(
            formatVersion = 1,
            neteaseAuth = SavedCookieConfigSnapshot(
                cookies = linkedMapOf("MUSIC_U" to "active"),
                savedAt = 123L,
                accounts = listOf(
                    NeteaseAccountConfigSnapshot(
                        accountId = "id-a",
                        userId = 11L,
                        nickname = "甲",
                        avatarUrl = "https://example.com/a.png",
                        cookies = linkedMapOf("MUSIC_U" to "token-a"),
                        savedAt = 111L,
                        isPrimary = true
                    ),
                    NeteaseAccountConfigSnapshot(
                        accountId = "id-b",
                        cookies = linkedMapOf("MUSIC_U" to "token-b"),
                        savedAt = 222L
                    )
                ),
                activeAccountId = "id-b"
            )
        )

        val decoded = AppConfigBackupCodec.decode(AppConfigBackupCodec.encode(payload))

        assertEquals(payload, decoded)
        assertEquals(2, decoded.neteaseAuth.accounts.size)
        assertEquals("id-b", decoded.neteaseAuth.activeAccountId)
        assertTrue(decoded.neteaseAuth.hasData())
        assertFalse(SavedCookieConfigSnapshot().hasData())
    }
}
