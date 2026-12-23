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
    Volume("player.volume", ModPermissionRisk.Medium);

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
    BeforeDownload("download.before", ModPermission.Downloads);

    /** 位掩码是 32 位的，钩子多到放不下时要换成 Long */
    val bit: Int get() = 1 shl ordinal

    companion object {
        private val byId = entries.associateBy(ModHook::id)

        fun find(id: String): ModHook? = byId[id]
    }
}
