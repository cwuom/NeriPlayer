package moe.ouom.neriplayer.ui.screen.tab.settings.page

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.outlined.Lyrics
import androidx.compose.material.icons.outlined.OpenWith
import androidx.compose.material.icons.outlined.SurroundSound
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.ColorLens
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.vector.ImageVector
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ksp.annotations.AutoSettingsSectionEntry
import moe.ouom.neriplayer.R as AppR

internal enum class SettingsPage(
    val titleRes: Int,
    val descriptionRes: Int,
    val icon: ImageVector
) {
    General(
        AutoSettingsSchema.general.metadata,
        Icons.Outlined.Settings
    ),
    Language(
        titleRes = CoreCommonR.string.settings_page_language,
        descriptionRes = CoreCommonR.string.settings_page_language_desc,
        icon = Icons.Outlined.Translate
    ),
    AudioEffects(
        titleRes = AppR.string.settings_audio_effects_title,
        descriptionRes = AppR.string.settings_audio_effects_desc,
        icon = Icons.Outlined.GraphicEq
    ),
    SpatialAudio(
        titleRes = CoreCommonR.string.settings_spatial_audio,
        descriptionRes = CoreCommonR.string.settings_page_spatial_desc,
        icon = Icons.Outlined.SurroundSound
    ),
    Theme(
        AutoSettingsSchema.theme.metadata,
        Icons.Outlined.Palette
    ),

    /** 调色风格与色彩空间，从主题页的颜色卡片进入。 */
    ThemePalette(
        titleRes = CoreCommonR.string.settings_page_theme_palette,
        descriptionRes = CoreCommonR.string.settings_page_theme_palette_desc,
        icon = Icons.Outlined.ColorLens
    ),
    Accounts(
        titleRes = CoreCommonR.string.settings_page_accounts,
        descriptionRes = CoreCommonR.string.settings_accounts_desc,
        icon = Icons.Filled.AccountCircle
    ),
    Personalization(
        titleRes = CoreCommonR.string.settings_page_home_start,
        descriptionRes = CoreCommonR.string.settings_page_home_start_desc,
        icon = Icons.Outlined.Tune
    ),
    NowPlaying(
        titleRes = CoreCommonR.string.settings_page_now_playing,
        descriptionRes = CoreCommonR.string.settings_page_now_playing_desc,
        icon = Icons.Outlined.Album
    ),
    Motion(
        AutoSettingsSchema.motion.metadata,
        Icons.Outlined.Bolt
    ),
    Lyrics(
        titleRes = CoreCommonR.string.settings_page_lyrics,
        descriptionRes = CoreCommonR.string.settings_page_lyrics_desc,
        icon = Icons.Outlined.Lyrics
    ),

    /** 各歌词来源的默认偏移，从歌词页进入。 */
    LyricOffsets(
        titleRes = CoreCommonR.string.settings_page_lyric_offsets,
        descriptionRes = CoreCommonR.string.settings_page_lyric_offsets_desc,
        icon = Icons.Outlined.Timer
    ),
    Ai(
        titleRes = CoreCommonR.string.settings_page_ai,
        descriptionRes = CoreCommonR.string.settings_page_ai_desc,
        icon = Icons.Outlined.Memory
    ),
    ExternalLyrics(
        titleRes = CoreCommonR.string.settings_page_external_lyrics,
        descriptionRes = CoreCommonR.string.settings_page_external_lyrics_desc,
        icon = Icons.Outlined.Subtitles
    ),
    FloatingLyricsStyle(
        titleRes = CoreCommonR.string.settings_floating_lyrics_style_page,
        descriptionRes = CoreCommonR.string.settings_floating_lyrics_style_page_desc,
        icon = Icons.Outlined.TextFields
    ),
    FloatingLyricsPosition(
        titleRes = CoreCommonR.string.settings_floating_lyrics_position_page,
        descriptionRes = CoreCommonR.string.settings_floating_lyrics_position_page_desc,
        icon = Icons.Outlined.OpenWith
    ),
    XiaomiSuperIsland(
        titleRes = AutoSettingsSchema.lyrics.xiaomiSuperIslandLyricEnabled.titleRes,
        descriptionRes = AutoSettingsSchema.lyrics.xiaomiSuperIslandLyricEnabled.descriptionRes,
        icon = Icons.Outlined.Subtitles
    ),
    Network(
        AutoSettingsSchema.network.metadata,
        Icons.Outlined.Router
    ),
    Playback(
        AutoSettingsSchema.playback.metadata,
        Icons.AutoMirrored.Outlined.PlaylistPlay
    ),
    UsbExclusive(
        titleRes = CoreCommonR.string.settings_usb_exclusive_playback,
        descriptionRes = CoreCommonR.string.settings_usb_exclusive_page_desc,
        icon = Icons.Outlined.Usb
    ),
    MusicServers(
        titleRes = CoreCommonR.string.server_manage,
        descriptionRes = CoreCommonR.string.server_settings_desc,
        icon = Icons.Outlined.LibraryMusic
    ),
    AudioQuality(
        AutoSettingsSchema.audioQuality.metadata,
        Icons.Filled.Audiotrack
    ),
    Storage(
        AutoSettingsSchema.storage.metadata,
        Icons.Outlined.Storage
    ),
    StorageCacheDetails(
        titleRes = CoreCommonR.string.settings_storage_cache_details,
        descriptionRes = CoreCommonR.string.settings_storage_cache_details_desc,
        icon = Icons.Outlined.Storage
    ),
    Downloads(
        AutoSettingsSchema.download.metadata,
        Icons.Outlined.Download
    ),
    Backup(
        AutoSettingsSchema.backup.metadata,
        Icons.Outlined.Sync
    ),
    ListenTogether(
        titleRes = CoreCommonR.string.listen_together_title,
        descriptionRes = CoreCommonR.string.settings_listen_together_expand,
        icon = Icons.Outlined.Cloud
    ),
    AppUpdate(
        AutoSettingsSchema.appUpdate.metadata,
        Icons.Outlined.SystemUpdate
    ),
    About(
        titleRes = CoreCommonR.string.settings_about,
        descriptionRes = CoreCommonR.string.settings_about_desc,
        icon = Icons.Outlined.Info
    ),

    /** 心动模式「不喜欢」名单管理页，从播放设置页的心动说明行进入。 */
    HeartbeatDislike(
        titleRes = CoreCommonR.string.settings_heartbeat_dislike_title,
        descriptionRes = CoreCommonR.string.settings_heartbeat_dislike_desc,
        icon = Icons.Outlined.ThumbDown
    ),
    Mods(
        titleRes = CoreCommonR.string.mod_page_title,
        descriptionRes = CoreCommonR.string.mod_page_desc,
        icon = Icons.Outlined.Extension
    ),

    /** 单个模组的权限与设置，从模组列表进入 */
    ModDetail(
        titleRes = CoreCommonR.string.mod_detail_title,
        descriptionRes = CoreCommonR.string.mod_detail_desc,
        icon = Icons.Outlined.Extension
    ),

    // 已并入其他页面，见 destination。旧版本用 rememberSaveable 存过这些枚举值，删掉会在恢复时崩溃
    Content(CoreCommonR.string.settings_page_language, CoreCommonR.string.settings_page_language_desc, Icons.Outlined.Translate),
    Background(AutoSettingsSchema.theme.metadata, Icons.Outlined.Palette),
    PlaybackSource(AutoSettingsSchema.audioQuality.metadata, Icons.Filled.Audiotrack),
    TrafficManagement(AutoSettingsSchema.network.metadata, Icons.Outlined.Router);

    constructor(section: AutoSettingsSectionEntry, fallbackIcon: ImageVector) : this(
        titleRes = section.titleRes,
        descriptionRes = section.descriptionRes,
        icon = section.icon.toSettingsPageIcon(fallbackIcon)
    )
}

/** Lets nested settings rows open a second-level page without threading callbacks through. */
internal val LocalSettingsPageNavigator = staticCompositionLocalOf<((SettingsPage) -> Unit)?> { null }

/** One titled block of the settings home. */
internal class SettingsHomeGroup(val titleRes: Int, val pages: List<SettingsPage>)

/** What people look for first comes first: who they are signed in as, then what they hear, read and see. */
internal val SettingsHomeGroups: List<SettingsHomeGroup> = listOf(
    SettingsHomeGroup(
        CoreCommonR.string.settings_group_account,
        listOf(SettingsPage.Accounts, SettingsPage.Backup, SettingsPage.ListenTogether)
    ),
    SettingsHomeGroup(
        CoreCommonR.string.settings_group_playback,
        listOf(
            SettingsPage.Playback,
            SettingsPage.AudioQuality,
            SettingsPage.AudioEffects,
            SettingsPage.SpatialAudio,
            SettingsPage.UsbExclusive
        )
    ),
    SettingsHomeGroup(
        CoreCommonR.string.settings_group_lyrics,
        listOf(SettingsPage.Lyrics, SettingsPage.ExternalLyrics, SettingsPage.Ai)
    ),
    SettingsHomeGroup(
        CoreCommonR.string.settings_group_look,
        listOf(
            SettingsPage.Theme,
            SettingsPage.NowPlaying,
            SettingsPage.Personalization,
            SettingsPage.Motion
        )
    ),
    SettingsHomeGroup(
        CoreCommonR.string.settings_group_storage,
        listOf(SettingsPage.Downloads, SettingsPage.Storage, SettingsPage.Network)
    ),
    SettingsHomeGroup(
        CoreCommonR.string.settings_group_app,
        listOf(SettingsPage.General, SettingsPage.Language, SettingsPage.Mods, SettingsPage.About)
    )
)

/** Where a page that was merged into another one leads now; every other page is its own destination. */
internal val SettingsPage.destination: SettingsPage
    get() = when (this) {
        SettingsPage.Content -> SettingsPage.Language
        SettingsPage.Background -> SettingsPage.Theme
        SettingsPage.PlaybackSource -> SettingsPage.AudioQuality
        SettingsPage.TrafficManagement -> SettingsPage.Network
        else -> this
    }

internal fun SettingsPage.backTargetPage(): SettingsPage? = when (this) {
    SettingsPage.MusicServers -> SettingsPage.Accounts
    SettingsPage.StorageCacheDetails -> SettingsPage.Storage
    SettingsPage.ThemePalette -> SettingsPage.Theme
    SettingsPage.LyricOffsets -> SettingsPage.Lyrics
    SettingsPage.XiaomiSuperIsland,
    SettingsPage.FloatingLyricsStyle,
    SettingsPage.FloatingLyricsPosition -> SettingsPage.ExternalLyrics
    // 只从关于页进入，返回时回到关于页而不是设置首页
    SettingsPage.AppUpdate -> SettingsPage.About
    // 只从播放设置页的心动说明行进入，返回时回到播放设置而不是设置首页
    SettingsPage.HeartbeatDislike -> SettingsPage.Playback
    SettingsPage.ModDetail -> SettingsPage.Mods
    else -> null
}
