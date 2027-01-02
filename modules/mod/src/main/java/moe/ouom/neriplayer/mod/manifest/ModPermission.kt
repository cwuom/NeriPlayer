package moe.ouom.neriplayer.mod.manifest

/** 展示权限时的提醒强度，不影响核对规则 */
enum class ModPermissionRisk { Low, Medium, High }

/**
 * 模组能申请的全部权限。[id] 写在脚本头部，也存进授权记录，公开后不能改名
 *
 * 没有列在这里的能力（账号凭据、文件、其他模组的数据）对模组不存在，也就无从申请
 */
enum class ModPermission(val id: String, val risk: ModPermissionRisk) {
    Network("network", ModPermissionRisk.Medium),
    LocalNetwork("network.lan", ModPermissionRisk.High),
    Storage("storage", ModPermissionRisk.Low),
    Source("source", ModPermissionRisk.Medium),
    Account("account", ModPermissionRisk.High),
    PlayerRead("player.read", ModPermissionRisk.Medium),
    AudioRead("audio.read", ModPermissionRisk.Medium),
    PlayerControl("player.control", ModPermissionRisk.Medium),
    PlaybackModify("playback.modify", ModPermissionRisk.High),
    AudioEffects("audio.effects", ModPermissionRisk.Medium),
    LyricsModify("lyrics.modify", ModPermissionRisk.Low),
    SearchModify("search.modify", ModPermissionRisk.Medium),
    ListsModify("lists.modify", ModPermissionRisk.Medium),
    MetadataModify("metadata.modify", ModPermissionRisk.Medium),
    Downloads("downloads", ModPermissionRisk.Medium),
    LibraryRead("library.read", ModPermissionRisk.Medium),
    LibraryWrite("library.write", ModPermissionRisk.High),
    PlatformRead("platform.read", ModPermissionRisk.High),
    PlatformWrite("platform.write", ModPermissionRisk.High),
    Server("server", ModPermissionRisk.High),
    LanServer("server.lan", ModPermissionRisk.High),
    Menu("ui.menu", ModPermissionRisk.Low),
    Toast("ui.toast", ModPermissionRisk.Low),
    Dialog("ui.dialog", ModPermissionRisk.Low),
    Share("ui.share", ModPermissionRisk.Medium),
    Background("ui.background", ModPermissionRisk.Low),
    Effect("ui.effect", ModPermissionRisk.Low),
    Icon("ui.icon", ModPermissionRisk.Low),
    Theme("ui.theme", ModPermissionRisk.Low),
    Text("ui.text", ModPermissionRisk.High),
    HistoryRead("history.read", ModPermissionRisk.High),
    DownloadsRead("downloads.read", ModPermissionRisk.Medium),
    DownloadsWrite("downloads.write", ModPermissionRisk.High),
    Vibrate("ui.vibrate", ModPermissionRisk.Low),
    Sound("ui.sound", ModPermissionRisk.Low),
    Volume("player.volume", ModPermissionRisk.Medium),
    Device("device.state", ModPermissionRisk.Low),
    HistoryModify("history.modify", ModPermissionRisk.Low),
    Gesture("ui.gesture", ModPermissionRisk.High),
    Page("ui.page", ModPermissionRisk.Low),
    Bar("ui.bar", ModPermissionRisk.Low),
    Home("ui.home", ModPermissionRisk.High);

    companion object {
        private val byId = entries.associateBy(ModPermission::id)

        fun find(id: String): ModPermission? = byId[id]
    }
}

/** 钩子与事件要求的权限，注册快照和每次派发都会核对 */
enum class ModHook(val id: String, val permission: ModPermission) {
    TrackChanged("player.track", ModPermission.PlayerRead),
    StateChanged("player.state", ModPermission.PlayerRead),
    TrackFinished("player.finished", ModPermission.PlayerRead),
    ResolvePlayback("playback.resolve", ModPermission.PlaybackModify),
    LoadLyrics("lyrics.load", ModPermission.LyricsModify),
    SearchResults("search.results", ModPermission.SearchModify),
    TrackCompleted("player.completed", ModPermission.PlayerRead),
    QueueChanged("queue.changed", ModPermission.PlayerRead),
    LyricLine("lyrics.line", ModPermission.PlayerRead),
    LyricWord("lyrics.word", ModPermission.PlayerRead),
    AudioAnalysis("audio.analysis", ModPermission.PlayerRead),
    LibraryChanged("library.changed", ModPermission.LibraryRead),
    FavoriteChanged("library.favorite", ModPermission.LibraryRead),
    DownloadFinished("download.finished", ModPermission.Downloads),
    BeforePlay("player.beforePlay", ModPermission.PlaybackModify),
    BeforeNext("player.beforeNext", ModPermission.PlaybackModify),
    ArrangeQueue("queue.transform", ModPermission.PlaybackModify),
    LoadPlaylist("playlist.load", ModPermission.ListsModify),
    Recommendations("recommend.results", ModPermission.ListsModify),
    LoadCover("cover.load", ModPermission.MetadataModify),
    LoadMetadata("metadata.load", ModPermission.MetadataModify),
    SearchQuery("search.query", ModPermission.SearchModify),
    BeforeDownload("download.before", ModPermission.Downloads),
    QueueEnding("queue.ending", ModPermission.PlaybackModify),
    RecoverPlayback("player.recover", ModPermission.PlaybackModify),
    ChooseQuality("playback.quality", ModPermission.PlaybackModify),
    RecordHistory("history.record", ModPermission.HistoryModify),
    NotificationText("notification.text", ModPermission.MetadataModify),
    ShareText("share.text", ModPermission.Share),
    DownloadTags("download.tags", ModPermission.Downloads),
    PlayerError("player.error", ModPermission.PlayerRead),
    PlayerSeeked("player.seeked", ModPermission.PlayerRead),
    PlayerMode("player.mode", ModPermission.PlayerRead),
    PlayerQuality("player.quality", ModPermission.PlayerRead),
    OutputChanged("output.changed", ModPermission.PlayerRead),
    VolumeChanged("volume.changed", ModPermission.PlayerRead),
    TimerChanged("timer.changed", ModPermission.PlayerRead),
    NetworkChanged("network.changed", ModPermission.Device),
    PowerChanged("power.changed", ModPermission.Device),
    AppVisible("app.visible", ModPermission.Device),
    AppTheme("app.theme", ModPermission.Device),
    PlaybackLimited("playback.limited", ModPermission.PlaybackModify),
    AppStarted("app.started", ModPermission.Device);

    /** 位掩码是 64 位的，最多放得下 64 个 */
    val bit: Long get() = 1L shl ordinal

    companion object {
        private val byId = entries.associateBy(ModHook::id)

        fun find(id: String): ModHook? = byId[id]
    }
}
