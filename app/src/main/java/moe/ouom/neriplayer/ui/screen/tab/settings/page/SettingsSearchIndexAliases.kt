package moe.ouom.neriplayer.ui.screen.tab.settings.page

import moe.ouom.neriplayer.data.settings.generated.AutoSettingInfo

private fun AutoSettingInfo.searchAliases(): List<String> {
    val keyTokens = keyName.split('_')
    val propertyTokens = propertyName.split(Regex("(?=[A-Z])"))
    return keyTokens + propertyTokens + SettingSearchAliases[keyName].orEmpty()
}

internal fun AutoSettingInfo.searchTokens(
    title: String,
    description: String
): List<String> {
    return listOf(
        title,
        description,
        keyName,
        propertyName
    ) + searchAliases()
}

internal fun SettingsPage.searchAliases(): List<String> {
    return PageSearchAliases[this].orEmpty()
}

private val PageSearchAliases = mapOf(
    SettingsPage.Mods to listOf(
        "mod", "mods", "plugin", "extension", "addon", "script", "lx", "lxmusic", "source",
        "mozu", "chajian", "luoxue", "yinyuan", "模组", "插件", "扩展", "脚本", "洛雪", "音源"
    ),
    SettingsPage.General to listOf("general", "basic", "tongyong", "jichu"),
    SettingsPage.AudioEffects to listOf(
        "audio effects", "sound effects", "dsp", "eq", "equalizer", "preset", "speed", "pitch",
        "yinxiao", "junhengqi", "beisu", "yindiao", "音效", "均衡器", "倍速", "变速", "音调"
    ),
    SettingsPage.Theme to listOf(
        "theme", "dark", "light", "color", "palette", "zhuti", "yanse",
        "background", "wallpaper", "image", "beijing", "bizhi",
        "font", "ttf", "otf", "typeface", "ziti", "字体"
    ),
    SettingsPage.Accounts to listOf(
        "account",
        "login",
        "cookie",
        "netease",
        "bili",
        "youtube",
        "zhanghao",
        "denglu",
        "pingtai",
        "sanfang",
        "third party",
        "platform"
    ),
    SettingsPage.Personalization to listOf("home", "start", "startup", "keyboard", "shouye", "qidong"),
    SettingsPage.NowPlaying to listOf("now playing", "player", "cover", "vinyl", "badge", "controls", "immersive", "bofangye", "fengmian"),
    SettingsPage.Language to listOf(
        "language", "locale", "language and region", "region", "country", "yuyan",
        "界面语言", "内容语言", "语言与地区", "国家", "地区"
    ),
    SettingsPage.ExternalLyrics to listOf(
        "floating", "desktop lyrics", "status bar", "island", "bluetooth", "lyricon", "amll",
        "live update", "xuanfu", "zhuangtailan", "lingdongdao", "chaojidao"
    ),
    SettingsPage.FloatingLyricsStyle to listOf(
        "floating", "desktop lyrics", "font size", "color", "outline", "shadow", "opacity", "translation",
        "xuanfu", "zihao", "yanse", "miaobian", "yinying", "toumingdu", "字号", "颜色", "描边", "阴影", "不透明度"
    ),
    SettingsPage.FloatingLyricsPosition to listOf(
        "floating", "desktop lyrics", "position", "width", "alignment", "landscape", "portrait",
        "xuanfu", "weizhi", "kuandu", "duiqi", "位置", "宽度", "对齐", "横屏", "竖屏"
    ),
    SettingsPage.Motion to listOf("motion", "animation", "glass", "blur", "dynamic", "dongxiao", "mohu"),
    SettingsPage.ThemePalette to listOf("palette", "monet", "material", "color spec", "seban", "quse", "色板", "取色"),
    SettingsPage.LyricOffsets to listOf("lyric offset", "delay", "sync", "pianyi", "yanchi", "歌词偏移", "延迟", "对不上"),
    SettingsPage.SpatialAudio to listOf(
        "spatial", "surround", "headphones", "airpods", "kongjian", "huanrao", "空间音频", "环绕", "全景声", "三维声", "耳机"
    ),
    SettingsPage.Ai to listOf(
        "ai", "model", "karaoke", "vocal", "separation", "alignment", "mood", "chorus",
        "moxing", "renshengfenli", "zhuzi", "模型", "人声分离", "卡拉 OK", "逐字", "对齐", "情绪", "副歌"
    ),
    SettingsPage.Lyrics to listOf(
        "lyrics", "lrc", "geci", "translation", "font size",
        "lyric source", "lyrics source", "lyric provider", "word timed", "word by word",
        "kugou", "netease", "qq music", "lrclib", "ttml", "geciyuan", "zhuci"
    ),
    SettingsPage.Network to listOf(
        "network", "proxy", "bypass", "DoH", "DNS", "HTTP", "SOCKS5", "daili", "wangluo",
        "traffic", "mobile", "roaming", "data", "liuliang"
    ),
    SettingsPage.Playback to listOf("playback", "audio", "queue", "volume", "fade", "crossfade", "bofang"),
    SettingsPage.UsbExclusive to listOf("usb", "dac", "pcm", "uac", "exclusive", "bit perfect", "dizhan"),
    SettingsPage.AudioQuality to listOf(
        "quality", "lossless", "hires", "dolby", "bitrate", "yinzhi",
        "source", "fallback", "bili", "netease", "yinyuan", "huanyuan"
    ),
    SettingsPage.Storage to listOf(
        "storage",
        "cache",
        "clean",
        "space",
        "folder",
        "filename",
        "cunchu",
        "huancun"
    ),
    SettingsPage.StorageCacheDetails to listOf(
        "storage",
        "cache",
        "details",
        "space",
        "huancun",
        "xiangqing"
    ),
    SettingsPage.Downloads to listOf("download", "downloads", "threads", "parallel", "concurrency", "xiazai"),
    SettingsPage.Backup to listOf("backup", "sync", "github", "webdav", "import", "export", "beifen"),
    SettingsPage.ListenTogether to listOf("listen together", "room", "worker", "server", "yiqiting", "LAN", "Wi-Fi", "局域网", "一起听"),
    SettingsPage.AppUpdate to listOf("update", "upgrade", "release", "nightly", "ci", "delta", "gengxin", "shengji", "增量"),
    SettingsPage.About to listOf("about", "version", "debug", "guanyu")
)

private val SettingSearchAliases = mapOf(
    "favorite_target" to listOf("红心", "网易云红心", "收藏同步", "跨平台同步", "NetEase favorites", "heart button", "cross-platform sync"),
    "favorite_heart_enabled" to listOf("红心", "爱心", "收藏标记", "红心颜色", "主题色", "heart color", "liked songs", "hongxin"),
    "netease_playlist_sync_enabled" to listOf("歌单红心", "网易云歌单", "收藏歌单", "跨平台同步", "NetEase playlist favorites", "subscribe"),
    "coloros_lockscreen_lyrics_enabled" to listOf("ColorOS", "OPlus", "OxygenOS", "root", "shizuku", "锁屏岛", "锁屏歌词"),
    "live_update_lyric_enabled" to listOf("Live Update", "Live Activity", "Now Bar", "实时活动", "灵动岛", "胶囊", "状态栏歌词"),
    "dynamic_color" to listOf("material you", "monet", "auto color", "quse", "xitongquse"),
    "haptic_feedback_enabled" to listOf("vibration", "touch", "zhendong", "chugan"),
    "playback_service_idle_shutdown_minutes" to listOf("notification", "foreground", "idle", "tuichu"),
    "hide_tablet_navigation_bar" to listOf(
        "navigation bar", "system bar", "landscape", "daohanglan", "导航栏", "系统栏", "横屏", "车机"
    ),
    "mini_player_auto_hide_on_scroll" to listOf(
        "mini player", "playback card", "bottom player", "auto hide", "scroll", "collapse",
        "bofang kapian", "mini bofangqi", "zidong shouqi", "xiahua yincang",
        "播放卡片", "迷你播放器", "底部播放条", "自动收起", "下滑隐藏", "滑动收起"
    ),
    "always_record_logs_enabled" to listOf("log", "crash", "diagnostic", "rizhi"),
    "local_only_mode" to listOf("offline", "local player", "no network", "bendi", "lixian", "离线", "本地播放器", "纯本地"),
    "youtube_enabled" to listOf("yt", "ytm", "hide youtube", "disable youtube"),
    "netease_podcast_enabled" to listOf("podcast", "boke", "diantai", "hide podcast", "播客", "网易云播客", "电台"),
    "audio_quality" to listOf("netease", "wy", "wyy", "lossless", "hires", "wusun"),
    "youtube_audio_quality" to listOf("yt", "ytm", "very high", "bitrate"),
    "bili_audio_quality" to listOf("哔哩哔哩", "bzhan", "dolby", "hires"),
    "mobile_data_follow_default_audio_quality" to listOf("cellular", "4g", "5g", "liuliang"),
    "mobile_data_netease_audio_quality" to listOf("cellular netease", "wy liuliang"),
    "mobile_data_youtube_audio_quality" to listOf("cellular youtube", "yt liuliang"),
    "mobile_data_bili_audio_quality" to listOf("cellular bili", "哔哩哔哩流量", "bzhan liuliang"),
    "default_start_destination" to listOf("start page", "home", "tab", "qidongye"),
    "auto_show_keyboard" to listOf("keyboard", "input", "shurufa", "jianpan"),
    "show_song_subtitles" to listOf(
        "song subtitles", "translated title", "alias", "副标题", "译名", "别名", "副標題", "譯名", "別名", "fubiaoti"
    ),
    "home_card_continue" to listOf("continue", "recent", "jixu"),
    "home_card_bilibili" to listOf("bilibili", "bili", "哔哩哔哩", "B站", "音乐榜", "热门视频"),
    "home_card_trending" to listOf(
        "trending",
        "charts",
        "hot",
        "biao sheng",
        "xin ge",
        "new song"
    ),
    "home_card_radar" to listOf(
        "radar",
        "discover",
        "siren leidar",
        "fm",
        "leida gedan",
        "private"
    ),
    "home_card_recommended" to listOf(
        "recommend",
        "tuijian",
        "daily playlist",
        "high quality",
        "acg"
    ),
    "home_card_podcast" to listOf("podcast", "radio", "boke", "diantai", "播客", "电台"),
    "library_tab_order" to listOf(
        "library order",
        "tab order",
        "library tabs",
        "reorder",
        "媒体库顺序",
        "媒体库排序",
        "标签顺序",
        "排序"
    ),
    "explore_source_order" to listOf(
        "explore order",
        "source order",
        "search source",
        "reorder",
        "探索顺序",
        "来源排序",
        "音源顺序",
        "优先级",
        "排序"
    ),
    "home_major_order" to listOf(
        "home order",
        "section order",
        "sort",
        "reorder",
        "drag",
        "首页顺序",
        "模块顺序",
        "排序",
        "拖拽"
    ),
    "home_trending_order" to listOf(
        "trending order",
        "sub section",
        "reorder",
        "热力顺序",
        "子栏目"
    ),
    "home_trending_hidden" to listOf(
        "trending visible",
        "hidden",
        "热力显示",
        "隐藏"
    ),
    "home_radar_order" to listOf(
        "radar order",
        "sub section",
        "reorder",
        "雷达顺序",
        "子栏目"
    ),
    "home_radar_hidden" to listOf(
        "radar visible",
        "hidden",
        "雷达显示",
        "隐藏"
    ),
    "home_recommended_order" to listOf(
        "playlist order",
        "sub section",
        "reorder",
        "歌单顺序",
        "子栏目"
    ),
    "home_recommended_hidden" to listOf(
        "playlist visible",
        "hidden",
        "歌单显示",
        "隐藏"
    ),
    "home_podcast_order" to listOf("podcast order", "sub section", "reorder", "播客顺序", "子栏目"),
    "home_podcast_hidden" to listOf("podcast visible", "hidden", "播客显示", "隐藏"),
    "show_cover_source_badge" to listOf("badge", "source", "cover", "biaoshi"),
    "always_use_new_tab_style" to listOf("tab", "bottom bar", "new ui"),
    "ui_style" to listOf("style", "theme", "clean", "apple", "ios", "material", "fengge", "jianjie", "风格", "简洁"),
    "liquid_glass_enabled" to listOf("liquid glass", "glass", "refraction", "yetai boli", "液态玻璃"),
    "enhanced_visual_effects_enabled" to listOf(
        "visual effects",
        "ios",
        "menu",
        "popup",
        "dialog blur",
        "zengqiang shijue",
        "视觉效果",
        "弹窗",
        "菜单"
    ),
    "predictive_back_preview_enabled" to listOf("predictive back", "back gesture", "preview", "yuce fanhui", "预测性返回"),
    "nowplaying_style" to listOf(
        "vinyl", "record", "disc", "turntable", "player style", "changpian", "heijiao", "唱片", "黑胶", "碟片", "唱臂", "左右滑动", "切歌"
    ),
    "nowplaying_immersive_mode" to listOf("immersive", "fullscreen", "status bar", "chenjin", "沉浸"),
    "nowplaying_song_title_marquee_enabled" to listOf(
        "marquee",
        "scrolling title",
        "long song title",
        "song name",
        "chang geming"
    ),
    "nowplaying_keep_screen_on" to listOf("screen on", "wakelock", "changliang"),
    "nowplaying_toolbar_items" to listOf("dock", "工具栏", "按钮排序", "toolbar", "shortcuts"),
    "nowplaying_toolbar_dock_enabled" to listOf("toolbar", "dock", "controls"),
    "nowplaying_cover_lyrics_enabled" to listOf("cover lyrics", "fengmian geci", "lrc"),
    "nowplaying_progress_show_quality_switch" to listOf("quality switch", "progress", "jindutiao"),
    "nowplaying_progress_show_audio_codec" to listOf("codec", "aac", "flac", "bianma"),
    "nowplaying_progress_show_audio_spec" to listOf("sample rate", "bit depth", "guige"),
    "lyric_font_scale" to listOf("font", "size", "geci daxiao", "ziti"),
    "lyric_line_spacing_scale" to listOf("lyric gap", "line spacing", "line height", "歌词行距", "geci hangju"),
    "nowplaying_cover_lyric_font_scale" to listOf("cover lyric font", "font", "size", "fengmian geci"),
    "nowplaying_cover_translation_font_scale" to listOf("cover translation font", "translation", "fanyi"),
    "lyrics_page_lyric_font_scale" to listOf("lyrics page font", "full screen lyric", "geciye"),
    "lyrics_page_translation_font_scale" to listOf("lyrics page translation", "translation", "fanyi"),
    "ui_density_scale" to listOf("dpi", "scale", "zoom", "suofang"),
    "custom_font_path" to listOf(
        "font", "custom font", "app font", "ttf", "otf", "typeface",
        "ziti", "zidingyi ziti", "字体", "自定义字体", "应用字体", "外部字体"
    ),
    "background_image_uri" to listOf("wallpaper", "custom background", "beijingtu"),
    "background_image_blur" to listOf("wallpaper blur", "mohu", "gaosi"),
    "background_image_alpha" to listOf("opacity", "transparent", "touming"),
    "show_lyric_translation" to listOf("translation", "fanyi", "yiyu"),
    "lyric_translation_use_phonetic" to listOf("phonetic", "romaji", "kana", "zhuyin"),
    "lyric_chinese_conversion_enabled" to listOf(
        "simplified", "traditional", "simplified chinese", "traditional chinese", "jianti", "fanti", "jianfan"
    ),
    "advanced_lyrics_enabled" to listOf("lyrics animation", "amll", "dongci"),
    "coherent_feedback_enabled" to listOf("transition", "handoff", "drawer", "fankui"),
    "advanced_blur_enabled" to listOf("glass", "haze", "blur", "gaoji mohu"),
    "enhanced_advanced_blur_enabled" to listOf("glass", "background sampling", "jinjie mohu"),
    "enhanced_advanced_blur_radius_dp" to listOf("radius", "mohuqiangdu"),
    "advanced_blur_quality" to listOf("blur quality", "sampling", "mohu zhiliang"),
    "nowplaying_audio_reactive_enabled" to listOf("audio reactive", "visualizer", "yinpin fanying"),
    "nowplaying_dynamic_background_enabled" to listOf("dynamic background", "album color", "dongtai beijing"),
    "nowplaying_cover_blur_background_enabled" to listOf("cover blur", "fengmian mohu"),
    "nowplaying_cover_blur_amount" to listOf("cover blur radius", "mohu qiangdu"),
    "nowplaying_cover_blur_darken" to listOf("darken", "dim", "bianan"),
    "lyric_blur_enabled" to listOf("lyrics blur", "geci mohu", "gaosi"),
    "lyric_blur_amount" to listOf("lyrics blur amount", "geci qiangdu"),
    "lyricon_enabled" to listOf("lyricon", "external lyrics", "cimu"),
    "amll_lyrics_enabled" to listOf("amll", "ttml", "word timed"),
    "status_bar_lyrics_enabled" to listOf("status bar", "zhuangtailan", "lyric"),
    "floating_lyrics_enabled" to listOf("floating", "desktop lyrics", "xuanfu"),
    "external_bluetooth_lyrics_enabled" to listOf("bluetooth", "car", "lyric", "lanyageci", "bt"),
    "dynamic_island_lyrics_enabled" to listOf(
        "灵动岛",
        "dynamic island",
        "live activity",
        "always send",
        "bluetooth lyrics"
    ),
    "cloud_music_lyric_default_offset_ms" to listOf("netease lyrics offset", "wy geci pianyi"),
    "qq_music_lyric_default_offset_ms" to listOf("qq lyrics offset", "qq geci pianyi"),
    "kugou_lyric_default_offset_ms" to listOf("kugou lyrics offset", "kugou geci pianyi"),
    "lrclib_lyric_default_offset_ms" to listOf("lrclib lyrics offset"),
    "amll_ttml_lyric_default_offset_ms" to listOf("amll ttml lyrics offset"),
    "app_update_github_proxy_enabled" to listOf("mirror", "ghproxy", "gh-proxy", "daili", "镜像", "反代", "加速"),
    "bypass_proxy" to listOf("proxy", "vpn", "direct", "daili"),
    "listening_mcp_mods" to listOf("mcp", "ai", "llm", "mod", "claude", "cursor", "mozu"),
    "listening_mcp_usb_only" to listOf("mcp", "usb", "adb", "localhost"),
    "download_directory_uri" to listOf("folder", "path", "saf", "xiazai mulu"),
    "download_file_name_template" to listOf("filename", "template", "mingming"),
    "auto_download_favorites_enabled" to listOf("auto download", "liked songs", "offline", "zidong xiazai", "shoucang"),
    "download_metadata_post_processing_enabled" to listOf("taglib", "metadata", "lyrics embed"),
    "standardized_lyric_embedding_enabled" to listOf("lyrics embed", "lrc", "tag"),
    "download_ask_audio_quality" to listOf("download quality", "ask", "audio quality", "xunwen yin zhi"),
    "download_follow_playback_audio_quality" to listOf("download quality", "audio quality", "yin zhi"),
    "download_netease_audio_quality" to listOf("netease download quality", "wangyi yin zhi"),
    "download_youtube_audio_quality" to listOf("youtube download quality", "youtube yin zhi"),
    "download_bili_audio_quality" to listOf("bili download quality", "bilibili yin zhi"),
    "download_parallelism" to listOf("threads", "parallel", "concurrency", "bingfa"),
    "mobile_data_high_risk_prompt_enabled" to listOf("traffic warning", "roaming", "liuliang tishi"),
    "max_cache_size_bytes" to listOf("cache limit", "space", "huancun daxiao"),
    "silent_github_sync_failure" to listOf(
        "github",
        "sync notification",
        "sync failure",
        "failure notification",
        "zidongtongbu",
        "tongbushibai",
        "butishi",
        "jingmo"
    ),
    "playback_fade_in" to listOf("fade", "fade in", "fade out", "danru", "danchu", "drdc"),
    "playback_crossfade_next" to listOf("crossfade", "next fade", "qiege", "xiayishou", "drdc"),
    "playback_sleep_timer_finish_current_on_expiry" to listOf("sleep timer", "timer", "dingshi"),
    "playback_fade_in_duration_ms" to listOf("fade duration", "danru shichang"),
    "playback_fade_out_duration_ms" to listOf("fade duration", "danchu shichang"),
    "playback_crossfade_in_duration_ms" to listOf("crossfade duration", "xiayishou danru"),
    "playback_crossfade_out_duration_ms" to listOf("crossfade duration", "dangqianqu danchu"),
    "playback_volume_normalization_enabled" to listOf("normalization", "loudness", "yinliang yizhi"),
    "playback_loudness_max_boost_db" to listOf("replaygain", "loudness", "boost", "zuida tisheng"),
    "playback_high_resolution_output_enabled" to listOf("32 bit", "float", "hires", "gao jiexi"),
    "compatible_playback_enabled" to listOf(
        "no sound", "silent", "compatibility", "ffmpeg", "没有声音", "无声", "解码", "meiyou shengyin", "jianrong"
    ),
    "dislike_list_in_playback_enabled" to listOf(
        "dislike", "blocklist", "skip", "不喜欢", "不喜歡", "屏蔽", "拉黑", "跳过", "buxihuan", "pingbi", "lahei"
    ),
    "playback_volume_balance" to listOf("balance", "left right", "shengdao"),
    "keep_last_playback_progress" to listOf("resume", "progress", "jindu"),
    "remember_long_form_playback_progress" to listOf("podcast", "audiobook", "long form", "long video", "changyinpin", "长视频", "boke"),
    "netease_auto_source_switch" to listOf(
        "auto source",
        "bili fallback",
        "网易云自动换源",
        "自动还原",
        "自动换源",
        "还原",
        "huanyuan"
    ),
    "netease_local_source_fallback" to listOf(
        "local fallback",
        "本地音源",
        "本地还原",
        "bendi yinyuan"
    ),
    "netease_play_history_sync_enabled" to listOf(
        "网易云", "听歌记录", "听歌排行", "scrobble", "history", "tingge jilu"
    ),
    "bili_play_history_sync_enabled" to listOf(
        "哔哩哔哩", "观看历史", "历史记录", "watch history", "heartbeat", "lishi jilu"
    ),
    "server_play_history_sync_enabled" to listOf(
        "音乐服务器", "自建服务器", "navidrome", "subsonic", "opensubsonic", "scrobble", "播放记录", "听歌记录", "fuwuqi", "jilu"
    ),
    "server_favorite_sync_enabled" to listOf(
        "音乐服务器", "自建服务器", "navidrome", "subsonic", "opensubsonic", "star", "红心", "喜欢", "收藏", "fuwuqi", "shoucang"
    ),
    "track_chorus_enabled" to listOf("高潮", "副歌", "高潮点", "chorus", "climax", "hook", "highlight"),
    "track_mood_enabled" to listOf("情绪", "心情", "标签", "曲风", "mood", "emotion", "tag"),
    "auto_prepare_songs_enabled" to listOf("预处理", "提前算", "充电", "自动对齐", "wifi", "charging", "prepare", "yuchuli", "chongdian"),
    "spatial_audio_enabled" to listOf(
        "空间音频", "环绕", "全景声", "三维声", "耳机", "spatial", "surround", "headphones", "airpods", "kongjian", "huanrao"
    ),
    "spatial_app_render_enabled" to listOf("软件渲染", "双耳", "耳机", "render", "binaural", "headphones", "xuanran", "erji"),
    "track_insight_source" to listOf("高潮来源", "情绪来源", "本地分析", "chorus source", "mood source"),
    "bili_sponsor_block_enabled" to listOf(
        "哔哩哔哩",
        "sponsorblock",
        "skip intro",
        "自动跳过",
        "tiaoguo"
    ),
    "keep_playback_mode_state" to listOf("repeat", "shuffle", "mode", "suiji", "xunhuan"),
    "stop_on_bluetooth_disconnect" to listOf("bluetooth", "headset", "car", "lanyadukai"),
    "usb_exclusive_playback" to listOf("usb", "dac", "exclusive", "pcm", "bit perfect", "uac"),
    "allow_mixed_playback" to listOf("mix", "focus", "background audio", "hunbo"),
    "preempt_audio_focus" to listOf("audio focus", "qiangzhan", "ducking")
)
