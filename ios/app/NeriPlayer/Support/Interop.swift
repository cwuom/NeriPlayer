import Foundation
import NeriCore

// Kotlin 的数据类全部不可变，跨线程只读是安全的
extension Song: @retroactive @unchecked Sendable {}
extension CollectionRef: @retroactive @unchecked Sendable {}
extension CollectionDetail: @retroactive @unchecked Sendable {}
extension Shelf: @retroactive @unchecked Sendable {}
extension SearchPage: @retroactive @unchecked Sendable {}
extension DetailSection: @retroactive @unchecked Sendable {}
extension FeedPage: @retroactive @unchecked Sendable {}
extension LinkContent: @retroactive @unchecked Sendable {}
extension ListeningRange: @retroactive @unchecked Sendable {}
extension Lyrics: @retroactive @unchecked Sendable {}
extension LyricLine: @retroactive @unchecked Sendable {}
extension LyricWord: @retroactive @unchecked Sendable {}
extension LyricMatch: @retroactive @unchecked Sendable {}
extension LyricTexts: @retroactive @unchecked Sendable {}
extension LyricTexts {
    nonisolated convenience init(lyric: String, translation: String = "", romanization: String = "") {
        self.init(lyric: lyric, translation: translation, romanization: romanization, source: nil)
    }
}
extension ResolvedStream: @retroactive @unchecked Sendable {}
extension LocalPlaylist: @retroactive @unchecked Sendable {}
extension PlayedSong: @retroactive @unchecked Sendable {}
extension DownloadRecord: @retroactive @unchecked Sendable {}
extension AccountInfo: @retroactive @unchecked Sendable {}
extension ServerInfo: @retroactive @unchecked Sendable {}
extension AccountsState: @retroactive @unchecked Sendable {}
extension KotlinEnum: @retroactive @unchecked Sendable {}
extension LocalFile: @retroactive @unchecked Sendable {}
extension HotSearch: @retroactive @unchecked Sendable {}
extension ListeningReport: @retroactive @unchecked Sendable {}
extension ListeningDay: @retroactive @unchecked Sendable {}
extension ListenedSong: @retroactive @unchecked Sendable {}
extension ListenedGroup: @retroactive @unchecked Sendable {}
extension RecentCollection: @retroactive @unchecked Sendable {}
extension LibraryFolder: @retroactive @unchecked Sendable {}
extension SongInsight: @retroactive @unchecked Sendable {}
extension MoodReport: @retroactive @unchecked Sendable {}
extension SongMoodLine: @retroactive @unchecked Sendable {}
extension SubtitleChoice: @retroactive @unchecked Sendable {}
extension SkipRange: @retroactive @unchecked Sendable {}
extension WordTimings: @retroactive @unchecked Sendable {}
extension TimingRequest: @retroactive @unchecked Sendable {}
extension WordTimes: @retroactive @unchecked Sendable {}
extension HeardTimes: @retroactive @unchecked Sendable {}
extension SyncLyricAlignPlan: @retroactive @unchecked Sendable {}
extension CompletionState: @retroactive @unchecked Sendable {}
extension CompletionRow: @retroactive @unchecked Sendable {}
extension CompletionSongs: @retroactive @unchecked Sendable {}
extension SongCompleter: @retroactive @unchecked Sendable {}
extension CurationState: @retroactive @unchecked Sendable {}
extension CurationRow: @retroactive @unchecked Sendable {}
extension SongCuration: @retroactive @unchecked Sendable {}
extension FileTag: @retroactive @unchecked Sendable {}
extension EmbeddedAssets: @retroactive @unchecked Sendable {}
extension PreparedCover: @retroactive @unchecked Sendable {}
extension SyncConnection: @retroactive @unchecked Sendable {}
extension RoamingState: @retroactive @unchecked Sendable {}
extension HeartbeatState: @retroactive @unchecked Sendable {}
extension Dislike: @retroactive @unchecked Sendable {}
extension DislikeRule: @retroactive @unchecked Sendable {}
extension NeteaseRoamingMode: @retroactive @unchecked Sendable {}
extension LibraryIndex: @retroactive @unchecked Sendable {}
extension LibraryGroup: @retroactive @unchecked Sendable {}
extension SearchGroup: @retroactive @unchecked Sendable {}
extension SongIndex: @retroactive @unchecked Sendable {}
extension LibraryAlbumPage: @retroactive @unchecked Sendable {}
extension LibraryFolderPage: @retroactive @unchecked Sendable {}
extension HiddenSongs: @retroactive @unchecked Sendable {}
extension SongComment: @retroactive @unchecked Sendable {}
extension CommentPage: @retroactive @unchecked Sendable {}
extension CommentEmote: @retroactive @unchecked Sendable {}
extension CommentPicture: @retroactive @unchecked Sendable {}
extension SongEdit: @retroactive @unchecked Sendable {}
extension SongRecord: @retroactive @unchecked Sendable {}
extension SongEncyclopedia: @retroactive @unchecked Sendable {}
extension SongAward: @retroactive @unchecked Sendable {}
extension SongCredit: @retroactive @unchecked Sendable {}
extension Headphone: @retroactive @unchecked Sendable {}
extension LocalPlaylistSortOrder: @retroactive @unchecked Sendable {}
extension OrderPreview: @retroactive @unchecked Sendable {}
extension PlaylistChange: @retroactive @unchecked Sendable {}
extension PlaylistChangeSongs: @retroactive @unchecked Sendable {}
extension ImportPreview: @retroactive @unchecked Sendable {}
extension ImportSession: @retroactive @unchecked Sendable {}
extension ImportItem: @retroactive @unchecked Sendable {}
extension ImportChoice: @retroactive @unchecked Sendable {}
extension ImportPick: @retroactive @unchecked Sendable {}
extension ImportResult: @retroactive @unchecked Sendable {}
extension CopyReport: @retroactive @unchecked Sendable {}
extension LikesReport: @retroactive @unchecked Sendable {}
extension TogetherState: @retroactive @unchecked Sendable {}
extension TogetherMember: @retroactive @unchecked Sendable {}
extension TogetherRules: @retroactive @unchecked Sendable {}
extension TogetherProfile: @retroactive @unchecked Sendable {}
extension TogetherInvite: @retroactive @unchecked Sendable {}
extension LanState: @retroactive @unchecked Sendable {}
extension LanPerson: @retroactive @unchecked Sendable {}
extension LanRules: @retroactive @unchecked Sendable {}
extension LanNearbyRoom: @retroactive @unchecked Sendable {}
extension SongGuess: @retroactive @unchecked Sendable {}
extension HearingState: @retroactive @unchecked Sendable {}
// 一次录音只有一条线程往里交
extension RecognitionSink: @retroactive @unchecked Sendable {}
// 对外只有挂起函数和线程安全的状态流
extension SongRecognition: @retroactive @unchecked Sendable {}
extension ListenTogether: @retroactive @unchecked Sendable {}
extension LanTogether: @retroactive @unchecked Sendable {}
extension MusicCore: @retroactive @unchecked Sendable {}
extension Catalog: @retroactive @unchecked Sendable {}
extension SongComments: @retroactive @unchecked Sendable {}
extension SongDetails: @retroactive @unchecked Sendable {}
extension SoundStudio: @retroactive @unchecked Sendable {}
extension SongLyrics: @retroactive @unchecked Sendable {}
extension SongInsights: @retroactive @unchecked Sendable {}
extension RoamingStation: @retroactive @unchecked Sendable {}
extension CloudSync: @retroactive @unchecked Sendable {}
extension HeartbeatStation: @retroactive @unchecked Sendable {}
extension Dislikes: @retroactive @unchecked Sendable {}
extension PlaylistOrganizer: @retroactive @unchecked Sendable {}
extension PlaylistHistory: @retroactive @unchecked Sendable {}
extension PlaylistImports: @retroactive @unchecked Sendable {}
extension NeteaseLikes: @retroactive @unchecked Sendable {}
// 只在分析一首歌的那个任务里用，不会同时被两处碰到
extension AudioAnalysis: @retroactive @unchecked Sendable {}

extension String {
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
}

extension Song {
    var duration: Duration { .milliseconds(durationMs) }

    var artistLine: String {
        [artist, album == title ? "" : album].filter { !$0.isEmpty }.joined(separator: " · ")
    }

    var albumRef: CollectionRef? {
        guard let albumId, !albumId.isEmpty, platform == .netease || platform == .subsonic || platform == .mod else { return nil }
        return .make(platform: platform, kind: .album, id: albumId, title: album, coverUrl: coverUrl)
    }

    var artistRefs: [CollectionRef] {
        guard platform != .local else { return [] }
        return artists.filter { !$0.id.isEmpty && $0.id != "0" }.map {
            .make(platform: platform, kind: .artist, id: $0.id, title: $0.name, coverUrl: nil)
        }
    }

    /// 分享出去的是官方页面，本地和自建服务器的歌没有
    var shareURL: URL? {
        switch platform {
        case .netease: URL(string: "https://music.163.com/song?id=\(id)")
        case .bilibili: URL(string: "https://www.bilibili.com/video/\(id)")
        case .youtube: URL(string: "https://music.youtube.com/watch?v=\(id)")
        default: nil
        }
    }

    nonisolated var isRemote: Bool { platform != .local }
    /// 电台没有结尾，下不完
    nonisolated var canDownload: Bool { isRemote && !isStation }
}

extension CollectionRef {
    static func make(platform: Platform, kind: CollectionKind, id: String, title: String, coverUrl: String?) -> CollectionRef {
        CollectionRef(platform: platform, kind: kind, id: id, title: title, subtitle: "", coverUrl: coverUrl, trackCount: 0, playCount: 0, highlights: [], ownerId: "", isEditable: false, isPublic: false)
    }

    /// 没有封面时显示的图标
    var symbol: String {
        switch kind {
        case .artist: "music.microphone"
        case .album: "square.stack"
        case .chart: "chart.bar.fill"
        case .video: "play.rectangle"
        case .favoriteFolder: "folder"
        case .season, .series: "rectangle.stack"
        case .watchLater: "clock"
        case .cloudDrive: "icloud"
        case .creatorItems: "square.grid.2x2"
        case .genre: "guitars"
        case .podcast: "mic"
        default: "music.note.list"
        }
    }
}

extension Platform {
    var displayName: LocalizedStringResource {
        switch self {
        case .netease: "网易云音乐"
        case .bilibili: "哔哩哔哩"
        case .youtube: "YouTube Music"
        case .subsonic: "音乐服务器"
        case .mod: "模组"
        default: "本地"
        }
    }
}

extension AccountsState {
    /// 登录了这首歌所在的平台才能点赞和发言，过期的要重新登录
    func canComment(on song: Song) -> Bool {
        switch song.platform {
        case .netease: netease?.isExpired == false
        case .bilibili: bilibili?.isExpired == false
        default: false
        }
    }
}

extension AudioQuality {
    static func options(for platform: Platform) -> [AudioQuality] { companion.options(platform: platform) }

    /// 同一档在各平台叫法不一样，和安卓用同样的名字。杜比选不了，但一起听的房主放的、以前下载的可能就是它
    func title(on platform: Platform) -> LocalizedStringResource {
        switch (self == .dolby && platform == .bilibili ? self : fit(platform: platform), platform) {
        case (.low, .youtube): "标准"
        case (.low, _): "低"
        case (.standard, .netease): "标准"
        case (.standard, _): "中"
        case (.higher, _): "较高"
        case (.high, .netease): "极高"
        case (.high, _): "高"
        case (.lossless, .youtube): "极高"
        case (.lossless, _): "无损"
        case (.hires, _): "Hi-Res"
        case (.surround, _): "高清环绕声"
        case (.immersive, _): "沉浸环绕声"
        case (.master, _): "超清母带"
        default: "杜比全景声"
        }
    }

    /// 选了不一定放得出来的档位，要先说清楚
    func warning(on platform: Platform) -> LocalizedStringResource? {
        switch platform {
        case .netease where fit(platform: platform).ordinal >= AudioQuality.lossless.ordinal: "无损和更高的音质要网易云会员，没有会员时可能放不出来。"
        default: nil
        }
    }
}

extension Error {
    var kind: ErrorKind {
        ((self as NSError).userInfo["KotlinException"] as? NeriException)?.kind ?? .unknown
    }

    /// 给用户看的原因。模组出的问题说得比分类更具体
    var words: LocalizedStringResource { modTrouble?.text ?? kind.text }

    var isCancellation: Bool {
        self is CancellationError || (self as NSError).userInfo["KotlinException"] is KotlinCancellationException
    }
}

extension ErrorKind {
    var text: LocalizedStringResource {
        switch self {
        case .offline: "连不上网络，请检查网络后重试"
        case .timeout: "网络太慢，请求超时了"
        case .loginRequired: "需要先登录，或登录已失效"
        case .purchaseRequired: "需要会员或单独购买才能播放完整版"
        case .unavailable: "暂时没有版权，或内容已下架"
        case .disliked: "这次取到的歌都在不喜欢名单里，换个模式试试"
        case .rateLimited: "请求太频繁，请稍后再试"
        case .badCredentials: "服务器地址、用户名或密码不正确"
        case .badResponse: "服务返回了无法识别的内容"
        case .storage: "读写本机数据失败"
        case .nameInvalid: "名字不能为空，也不能和系统歌单重名"
        case .nameTaken: "已经有同名的歌单了"
        case .forbidden: "这个账号没有权限这么做"
        case .notFound: "服务器上找不到它，或者服务器没有这个功能"
        case .serverDown: "音乐服务器暂时不可用，请稍后再试"
        case .insecure: "和音乐服务器建立不了安全连接，请检查它的证书"
        case .unsupported: "音乐服务器的版本太旧，做不了这件事"
        case .tooManySongs: "歌太多，这台服务器一次收不下"
        case .sharingOff: "这台服务器没有开启分享"
        default: "出了点问题，请重试"
        }
    }

    /// 下载时的说法，听不了和下不了的原因不一样
    var downloadText: LocalizedStringResource {
        switch self {
        case .purchaseRequired: "需要会员或单独购买，现在只拿得到试听片段"
        case .unavailable: "平台暂时没有这首歌的音源"
        case .storage: "存不下来，可能是空间不够"
        default: text
        }
    }

    var symbol: String {
        switch self {
        case .offline, .timeout: "wifi.slash"
        case .loginRequired, .badCredentials, .forbidden: "person.crop.circle.badge.exclamationmark"
        case .serverDown: "server.rack"
        case .insecure: "lock.open"
        case .purchaseRequired: "lock"
        case .unavailable: "music.note.slash"
        case .disliked: "hand.thumbsdown"
        default: "exclamationmark.triangle"
        }
    }
}
