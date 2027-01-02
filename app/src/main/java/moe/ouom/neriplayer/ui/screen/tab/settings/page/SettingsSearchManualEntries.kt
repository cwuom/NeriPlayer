package moe.ouom.neriplayer.ui.screen.tab.settings.page

import android.content.res.Resources
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeFeedKindIds
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeSectionIds
import moe.ouom.neriplayer.ui.screen.tab.settings.home.internationalHomeFeedKindSearchId
import moe.ouom.neriplayer.ui.screen.tab.settings.home.internationalHomeFeedKindTitles
import moe.ouom.neriplayer.ui.screen.tab.settings.home.internationalHomeSectionTitles

internal fun manualSettingsSearchEntries(resources: Resources, internationalEnabled: Boolean = false): List<SettingsSearchEntry> {
    fun entry(
        page: SettingsPage,
        titleRes: Int,
        descriptionRes: Int,
        id: String,
        aliases: List<String>,
        targetId: String = "manual:$id",
        order: Int = page.ordinal * 100 + 80
    ): SettingsSearchEntry {
        val title = resources.safeString(titleRes)
        val description = resources.safeString(descriptionRes)
        return SettingsSearchEntry(
            id = "manual:$id",
            page = page,
            title = title,
            description = description,
            tokens = listOf(
                title,
                description,
                id
            ) + aliases,
            targetId = targetId,
            order = order
        )
    }

    val discoveryEntries = if (internationalEnabled) {
        val section = resources.safeString(AppR.string.youtube_content_page)
        listOf(
            entry(SettingsPage.Language, AppR.string.youtube_content_hide_explicit, CoreCommonR.string.settings_page_language,
                "youtube_content_hide_explicit", listOf(section, "explicit", "露骨")),
            entry(SettingsPage.Language, AppR.string.youtube_content_hide_videos, CoreCommonR.string.settings_page_language,
                "youtube_content_hide_videos", listOf(section, "music videos", "MV", "音乐视频"))
        )
    } else emptyList()
    val internationalHomeEntries = if (internationalEnabled) {
        internationalHomeSectionTitles.map { (id, title) ->
            val aliases = when (id) {
                InternationalHomeSectionIds.SPOTLIGHT -> listOf("spotlight", "今日精选")
                InternationalHomeSectionIds.CONTINUE -> listOf("continue", "recent", "继续播放", "最近")
                else -> listOf("recommendations", "feed", "为你推荐", "推荐流")
            }
            entry(SettingsPage.Personalization, title, CoreCommonR.string.settings_personalization_home_section,
                "international_home_$id", aliases)
        } + entry(
            SettingsPage.Personalization, CoreCommonR.string.settings_home_major_order,
            CoreCommonR.string.settings_home_major_order_desc, "international_home_order",
            listOf("home order", "reorder", "sort", "首页顺序", "排序", "拖拽"),
            targetId = "manual:international_home_${InternationalHomeSectionIds.SPOTLIGHT}"
        ) + internationalHomeFeedKindTitles.map { (kind, title) ->
            val aliases = listOf("YouTube Music", kind, "recommendations", "首页推荐")
            entry(SettingsPage.Personalization, title, CoreCommonR.string.international_home_feed,
                internationalHomeFeedKindSearchId(kind), if (kind == InternationalHomeFeedKindIds.ARTIST) aliases + "艺人" else aliases)
        }
    } else emptyList()
    return listOf(
        entry(
            page = SettingsPage.Language,
            titleRes = CoreCommonR.string.language_setting_title,
            descriptionRes = CoreCommonR.string.language_select_title,
            id = "language",
            aliases = listOf(
                "语言设置",
                "设置语言",
                "选择语言",
                "language",
                "language setting",
                "app language",
                "locale",
                "lang",
                "yuyan",
                "yy",
                "zhongwen",
                "yingyu",
                "english",
                "chinese"
            ),
            order = 4
        ),
        entry(SettingsPage.Language, AppR.string.youtube_content_language, CoreCommonR.string.settings_page_language,
            "youtube_content_language", listOf("content language", "语言", "hl")),
        entry(SettingsPage.Language, AppR.string.youtube_content_country, CoreCommonR.string.settings_page_language,
            "youtube_content_country", listOf("region", "国家", "地区", "gl")),
        entry(
            page = SettingsPage.Language,
            titleRes = CoreCommonR.string.settings_content_region,
            descriptionRes = CoreCommonR.string.settings_content_region_desc,
            id = "content_region",
            aliases = listOf(
                "国际化",
                "国际版",
                "地区",
                "海外",
                "region",
                "country",
                "youtube music",
                "ytm",
                "home youtube",
                "explore youtube",
                "guojihua",
                "gjh",
                "qiehuanpingtai"
            ),
            order = 90
        ),
        entry(
            page = SettingsPage.Accounts,
            titleRes = CoreCommonR.string.settings_netease,
            descriptionRes = CoreCommonR.string.settings_netease_status_missing,
            id = "netease_login",
            aliases = listOf(
                "netease",
                "cloud music",
                "wy",
                "wyy",
                "wangyiyun",
                "cookie",
                "login",
                "qr",
                "denglu",
                "zhanghao",
                "sanfang",
                "third party",
                "platform"
            )
        ),
        entry(
            page = SettingsPage.Accounts,
            titleRes = CoreCommonR.string.settings_bilibili,
            descriptionRes = CoreCommonR.string.settings_bili_status_missing,
            id = "bili_login",
            aliases = listOf(
                "bili",
                "bilibili",
                "哔哩哔哩",
                "bzhan",
                "blbl",
                "cookie",
                "login",
                "qr",
                "denglu",
                "zhanghao",
                "sanfang",
                "third party",
                "platform"
            )
        ),
        entry(
            page = SettingsPage.Accounts,
            titleRes = CoreCommonR.string.common_youtube,
            descriptionRes = CoreCommonR.string.settings_youtube_status_missing,
            id = "youtube_login",
            aliases = listOf(
                "youtube",
                "yt",
                "ytm",
                "music",
                "cookie",
                "google",
                "login",
                "denglu",
                "zhanghao",
                "sanfang",
                "third party",
                "platform"
            )
        ),
        entry(
            page = SettingsPage.Theme,
            titleRes = CoreCommonR.string.settings_theme_mode,
            descriptionRes = CoreCommonR.string.settings_theme_mode_desc,
            id = "theme_mode",
            aliases = listOf("dark", "light", "system", "auto", "shense", "qianse", "zidong")
        ),
        entry(
            page = SettingsPage.Ai,
            titleRes = CoreCommonR.string.song_prepare_title,
            descriptionRes = CoreCommonR.string.settings_card_ai_prepare_desc,
            id = "song_prepare_queue",
            aliases = listOf("预处理", "队列", "进度", "prepare", "queue", "progress", "yuchuli", "duilie", "jindu")
        ),
        entry(
            page = SettingsPage.SpatialAudio,
            titleRes = CoreCommonR.string.headphone_calibration,
            descriptionRes = CoreCommonR.string.headphone_calibration_desc,
            id = "headphone_calibration",
            aliases = listOf("校准", "麦克风", "音色", "刺耳", "calibrate", "microphone", "tone", "jiaozhun", "erji")
        ),
        entry(
            page = SettingsPage.SpatialAudio,
            titleRes = CoreCommonR.string.head_fit,
            descriptionRes = CoreCommonR.string.head_fit_desc,
            id = "head_fit",
            aliases = listOf("方位", "头部大小", "左右", "direction", "head size", "fangwei", "jiaozhun")
        ),
        entry(
            page = SettingsPage.SpatialAudio,
            titleRes = CoreCommonR.string.spatial_placement,
            descriptionRes = CoreCommonR.string.spatial_way_placed_desc,
            id = "spatial_placement",
            aliases = listOf("六轨", "原样铺开", "人声居中", "包围感", "placement", "surround", "baiwei", "liugui")
        ),
        entry(
            page = SettingsPage.SpatialAudio,
            titleRes = CoreCommonR.string.spatial_strength,
            descriptionRes = CoreCommonR.string.spatial_strength_desc,
            id = "spatial_strength",
            aliases = listOf("人声", "鼓", "贝斯", "低音", "高音", "校准", "vocals", "drums", "bass", "treble", "rensheng", "diyin", "gaoyin")
        ),
        entry(
            page = SettingsPage.ThemePalette,
            titleRes = CoreCommonR.string.settings_theme_palette_style,
            descriptionRes = CoreCommonR.string.settings_theme_palette_style_desc,
            id = "theme_palette_style",
            aliases = listOf("palette", "color", "kolor", "monet", "seban", "quse")
        ),
        entry(
            page = SettingsPage.ThemePalette,
            titleRes = CoreCommonR.string.settings_theme_color_spec,
            descriptionRes = CoreCommonR.string.settings_theme_color_spec_desc,
            id = "theme_color_spec",
            aliases = listOf("color spec", "material", "2021", "2025", "secai", "guifan")
        ),
        entry(
            page = SettingsPage.Theme,
            titleRes = CoreCommonR.string.settings_theme_color,
            descriptionRes = CoreCommonR.string.settings_theme_color_desc,
            id = "theme_seed_color",
            aliases = listOf("accent", "seed", "custom color", "zhutise", "yanse")
        ),
        entry(
            page = SettingsPage.NowPlaying,
            titleRes = CoreCommonR.string.settings_nowplaying_control_placement,
            descriptionRes = CoreCommonR.string.settings_nowplaying_control_placement_desc,
            id = "nowplaying_control_placement",
            aliases = listOf(
                "播放按钮位置",
                "循环随机位置",
                "底部播放控件",
                "进度条移到底部",
                "playback controls position",
                "shuffle repeat position",
                "progress at bottom",
                "bofangweizhi"
            ),
            targetId = "setting:nowplaying_control_placement",
            order = SettingsPage.NowPlaying.ordinal * 100 + 32
        ),
        entry(
            page = SettingsPage.NowPlaying,
            titleRes = CoreCommonR.string.settings_nowplaying_control_size,
            descriptionRes = CoreCommonR.string.settings_nowplaying_control_size_desc,
            id = "nowplaying_control_size",
            aliases = listOf(
                "播放按钮大小",
                "播放页控件大小",
                "playback controls size",
                "now playing button size",
                "bofanganniu"
            ),
            targetId = "setting:nowplaying_control_size",
            order = SettingsPage.NowPlaying.ordinal * 100 + 34
        ),
        entry(
            page = SettingsPage.NowPlaying,
            titleRes = CoreCommonR.string.settings_lyrics_control_size,
            descriptionRes = CoreCommonR.string.settings_lyrics_control_size_desc,
            id = "lyrics_control_size",
            aliases = listOf(
                "歌词页控件大小",
                "歌词按钮大小",
                "lyrics controls size",
                "lyrics button size",
                "gecikongjian"
            ),
            targetId = "setting:lyrics_control_size",
            order = SettingsPage.NowPlaying.ordinal * 100 + 36
        ),
        entry(
            page = SettingsPage.Backup,
            titleRes = CoreCommonR.string.playlist_export,
            descriptionRes = CoreCommonR.string.playlist_export_desc,
            id = "playlist_export",
            aliases = listOf(
                "导出歌单",
                "歌单导出",
                "备份歌单",
                "导出播放列表",
                "playlist export",
                "export playlist",
                "daochugedan",
                "dcgd",
                "beifengedan",
                "bfgd"
            ),
            targetId = "manual:playlist_export",
            order = SettingsPage.Backup.ordinal * 100 + 10
        ),
        entry(
            page = SettingsPage.Backup,
            titleRes = CoreCommonR.string.playlist_import,
            descriptionRes = CoreCommonR.string.playlist_import_desc,
            id = "playlist_import",
            aliases = listOf(
                "导入歌单",
                "歌单导入",
                "恢复歌单",
                "导入播放列表",
                "playlist import",
                "import playlist",
                "daorugedan",
                "drgd",
                "huifugedan",
                "hfgd"
            ),
            targetId = "manual:playlist_import",
            order = SettingsPage.Backup.ordinal * 100 + 12
        ),
        entry(
            page = SettingsPage.Backup,
            titleRes = CoreCommonR.string.settings_export_config,
            descriptionRes = CoreCommonR.string.settings_export_config_desc,
            id = "config_export",
            aliases = listOf(
                "导出配置",
                "配置导出",
                "备份配置",
                "导出设置",
                "config export",
                "export config",
                "settings backup",
                "daochupeizhi",
                "dcpz",
                "beifenpeizhi",
                "bfpz"
            ),
            targetId = "manual:config_export",
            order = SettingsPage.Backup.ordinal * 100 + 14
        ),
        entry(
            page = SettingsPage.Backup,
            titleRes = CoreCommonR.string.settings_import_config,
            descriptionRes = CoreCommonR.string.settings_import_config_desc,
            id = "config_import",
            aliases = listOf(
                "导入配置",
                "配置导入",
                "恢复配置",
                "导入设置",
                "config import",
                "import config",
                "settings restore",
                "daorupeizhi",
                "drpz",
                "huifupeizhi",
                "hfpz"
            ),
            targetId = "manual:config_import",
            order = SettingsPage.Backup.ordinal * 100 + 16
        ),
        entry(
            page = SettingsPage.Backup,
            titleRes = CoreCommonR.string.github_auto_sync,
            descriptionRes = CoreCommonR.string.sync_config_desc,
            id = "github_sync",
            aliases = listOf("github", "git", "token", "sync", "tongbu", "beifen"),
            targetId = "manual:github_sync",
            order = SettingsPage.Backup.ordinal * 100 + 70
        ),
        entry(
            page = SettingsPage.Backup,
            titleRes = CoreCommonR.string.webdav_sync_title,
            descriptionRes = CoreCommonR.string.webdav_sync_desc,
            id = "webdav_sync",
            aliases = listOf("webdav", "dav", "sync", "tongbu", "beifen", "server", "url"),
            targetId = "manual:webdav_sync",
            order = SettingsPage.Backup.ordinal * 100 + 72
        ),
        entry(
            page = SettingsPage.Backup,
            titleRes = CoreCommonR.string.sync_auto,
            descriptionRes = CoreCommonR.string.sync_auto_desc,
            id = "github_auto_sync",
            aliases = listOf(
                "github",
                "git",
                "token",
                "sync",
                "automatic sync",
                "auto sync",
                "zidongtongbu",
                "tongbu"
            ),
            targetId = "manual:github_auto_sync",
            order = SettingsPage.Backup.ordinal * 100 + 74
        ),
        entry(
            page = SettingsPage.Backup,
            titleRes = CoreCommonR.string.webdav_sync_title,
            descriptionRes = CoreCommonR.string.webdav_auto_sync_desc,
            id = "webdav_auto_sync",
            aliases = listOf("webdav", "dav", "sync", "auto sync", "zidongtongbu", "tongbu"),
            targetId = "manual:webdav_auto_sync",
            order = SettingsPage.Backup.ordinal * 100 + 76
        ),
        entry(
            page = SettingsPage.ListenTogether,
            titleRes = CoreCommonR.string.lan_title,
            descriptionRes = CoreCommonR.string.lan_description,
            id = "lan_listen_together",
            aliases = listOf("LAN", "Wi-Fi", "局域网", "nudge", "偏移"),
            targetId = "manual:lan_listen_together"
        ),
        entry(
            page = SettingsPage.ListenTogether,
            titleRes = CoreCommonR.string.listen_together_join_room,
            descriptionRes = CoreCommonR.string.settings_listen_together_join_room_desc,
            id = "listen_together_join_room",
            aliases = listOf(
                "listen together",
                "lt",
                "join",
                "invite",
                "room",
                "link",
                "jiaru",
                "yaoqing",
                "yiqiting"
            )
        ),
        entry(
            page = SettingsPage.ListenTogether,
            titleRes = CoreCommonR.string.settings_listen_together_server_title,
            descriptionRes = CoreCommonR.string.settings_listen_together_expand,
            id = "listen_together_server",
            aliases = listOf("listen together", "lt", "worker", "room", "server", "url", "yiqiting")
        ),
        entry(
            page = SettingsPage.ListenTogether,
            titleRes = CoreCommonR.string.settings_listen_together_default_nickname_title,
            descriptionRes = CoreCommonR.string.listen_together_nickname,
            id = "listen_together_nickname",
            aliases = listOf("nickname", "name", "uuid", "shenfen", "nicheng", "yiqiting")
        ),
        entry(
            page = SettingsPage.Playback,
            titleRes = CoreCommonR.string.settings_playback_loudness_source_offsets,
            descriptionRes = CoreCommonR.string.settings_playback_loudness_source_offsets_desc,
            id = "playback_loudness_source_offsets",
            aliases = listOf("loudness", "offset", "bilibili", "netease", "youtube", "fenyuan", "响度")
        ),
        entry(
            page = SettingsPage.Storage,
            titleRes = CoreCommonR.string.settings_clear_cache,
            descriptionRes = CoreCommonR.string.settings_clear_cache_desc,
            id = "clear_cache",
            aliases = listOf("cache", "clean", "qingli", "huancun", "storage", "space"),
            targetId = "manual:clear_cache"
        ),
        entry(
            page = SettingsPage.About,
            titleRes = CoreCommonR.string.settings_about,
            descriptionRes = CoreCommonR.string.settings_about_desc,
            id = "about_debug",
            aliases = listOf("about", "version", "debug", "banben", "tiaoshi")
        ),
        entry(
            page = SettingsPage.About,
            titleRes = AppR.string.app_icon_title,
            descriptionRes = AppR.string.app_icon_search_desc,
            id = "about_app_icon",
            aliases = listOf("icon", "launcher", "logo", "tubiao", "zhuomian", "图标", "桌面", "换肤")
        )
    ) + audioEffectsSearchEntries(::entry) + internationalHomeEntries + discoveryEntries
}

private typealias ManualSearchEntryFactory =
    (SettingsPage, Int, Int, String, List<String>, String, Int) -> SettingsSearchEntry

private fun audioEffectsSearchEntries(entry: ManualSearchEntryFactory): List<SettingsSearchEntry> {
    val page = SettingsPage.AudioEffects
    val target = "page:${page.name}"
    fun audio(titleRes: Int, descriptionRes: Int, id: String, aliases: List<String>, offset: Int) =
        entry(page, titleRes, descriptionRes, id, aliases, target, page.ordinal * 100 + offset)
    return listOf(
        audio(
            AppR.string.audio_effects_eq_title, AppR.string.audio_effects_eq_desc, "audio_effects_eq",
            listOf("equalizer", "eq", "10 band", "junhengqi", "均衡", "频段"), 10
        ),
        audio(
            AppR.string.audio_effects_presets_title, AppR.string.audio_effects_presets_desc,
            "audio_effects_presets", listOf("preset", "rock", "pop", "jazz", "yuzhi", "风格", "摇滚", "流行"), 12
        ),
        audio(
            AppR.string.audio_effects_peq_title, AppR.string.audio_effects_peq_desc, "audio_effects_peq",
            listOf("autoeq", "parametric", "peq", "headphone", "erji", "jiaozheng", "耳机", "校正"), 14
        ),
        audio(
            AppR.string.audio_effects_tone_title, AppR.string.audio_effects_tone_desc, "audio_effects_tone",
            listOf("bass", "treble", "virtual bass", "diyin", "gaoyin", "低音", "高音", "重低音"), 16
        ),
        audio(
            AppR.string.audio_effects_space_title, AppR.string.audio_effects_space_desc,
            "audio_effects_space", listOf("reverb", "surround", "3d", "crossfeed", "width", "hunxiang", "环绕", "混响"), 18
        ),
        audio(
            AppR.string.audio_effects_dynamics_title, AppR.string.audio_effects_dynamics_desc,
            "audio_effects_dynamics", listOf("compressor", "limiter", "loudness", "yasuo", "压缩", "破音", "响度"), 20
        ),
        audio(
            AppR.string.audio_effects_speaker_title, AppR.string.audio_effects_speaker_desc,
            "audio_effects_speaker", listOf("speaker", "waifang", "yangshengqi", "外放", "扬声器", "喇叭"), 22
        ),
        audio(
            AppR.string.audio_effects_speed_title, AppR.string.audio_effects_speed_desc,
            "audio_effects_speed", listOf("speed", "pitch", "nightcore", "beisu", "yindiao", "倍速", "变调"), 24
        ),
        audio(
            AppR.string.audio_effects_power_mode, AppR.string.audio_effects_power_note,
            "audio_effects_power", listOf("battery", "power", "gonghao", "shengdian", "功耗", "省电"), 26
        )
    )
}
