import SwiftUI

/// 设置里的每一页。能从搜索、链接直接打开
enum SettingsPage: String, CaseIterable, Hashable {
    case look, home, tabs, mods, playback, sound, lyrics, recommend, prepare, spatial, together, reporting, storage, network, traffic, content, backup, general, about

    var title: LocalizedStringResource {
        switch self {
        case .look: "主题与背景"
        case .home: "首页内容"
        case .tabs: "媒体库标签顺序"
        case .mods: "模组"
        case .playback: "播放设置"
        case .sound: "均衡器与音效"
        case .lyrics: "歌词"
        case .recommend: "推荐与情绪"
        case .prepare: "预处理"
        case .spatial: "空间音频"
        case .together: "一起听"
        case .reporting: "听歌记录传给平台"
        case .storage: "下载与缓存"
        case .network: "网络"
        case .traffic: "流量统计"
        case .content: "内容与发现"
        case .backup: "备份与恢复"
        case .general: "通用"
        case .about: "关于"
        }
    }

    var symbol: String {
        switch self {
        case .look: "paintpalette"
        case .home: "music.note.house"
        case .tabs: "square.stack"
        case .mods: "puzzlepiece.extension"
        case .playback: "play.circle"
        case .sound: "slider.vertical.3"
        case .lyrics: "quote.bubble"
        case .recommend: "waveform.path.ecg"
        case .prepare: "clock.badge.checkmark"
        case .spatial: "headphones"
        case .together: "person.2"
        case .reporting: "clock.arrow.circlepath"
        case .storage: "arrow.down.circle"
        case .network: "network"
        case .traffic: "antenna.radiowaves.left.and.right"
        case .content: "globe"
        case .backup: "externaldrive"
        case .general: "gearshape"
        case .about: "info.circle"
        }
    }
}

struct SettingsPageView: View {
    let page: SettingsPage

    var body: some View {
        switch page {
        case .look: LookPage()
        case .home: HomeLayoutPage()
        case .tabs: LibraryTabsPage()
        case .mods: ModsPage()
        case .playback: PlaybackSettingsPage()
        case .sound: SoundPage()
        case .lyrics: LyricSettingsPage()
        case .recommend: RecommendPage()
        case .prepare: PreparePage()
        case .spatial: SpatialPage()
        case .together: TogetherSettingsPage(opensPanel: true)
        case .reporting: ReportingPage()
        case .storage: StorageSettingsPage()
        case .network: NetworkPage()
        case .traffic: TrafficPage()
        case .content: ContentPage()
        case .backup: BackupPage()
        case .general: GeneralPage()
        case .about: AboutPage()
        }
    }
}

/// 设置里能搜到的一项
struct SettingEntry: Identifiable {
    let title: LocalizedStringResource
    let route: Route
    let place: LocalizedStringResource
    var id: String { title.key + place.key }

    private init(_ title: LocalizedStringResource, _ page: SettingsPage) {
        self.title = title
        route = .setting(page)
        place = page.title
    }

    private init(_ title: LocalizedStringResource, _ route: Route, in place: LocalizedStringResource) {
        self.title = title
        self.route = route
        self.place = place
    }

    /// 名称里出现所有的词就算找到
    static func matching(_ query: String) -> [SettingEntry] {
        let words = query.split(whereSeparator: \.isWhitespace)
        guard !words.isEmpty else { return [] }
        return all.filter { entry in
            let text = String(localized: entry.title) + " " + String(localized: entry.place)
            return words.allSatisfy { text.localizedStandardContains($0) }
        }
    }

    private static let all: [SettingEntry] = SettingsPage.allCases.map { SettingEntry($0.title, $0) } + [
        .init("深浅色", .look), .init("主题色", .look), .init("自定义颜色", .look), .init("背景图片", .look), .init("应用图标", .look), .init("播放页背景", .look),
        .init("添加模组", .mods), .init("洛雪音源", .mods), .init("停用全部模组", .mods),
        .init("Wi‑Fi 下的音质", .playback), .init("移动网络下的音质", .playback), .init("用本地的歌顶上", .playback), .init("网易云自动换源", .playback),
        .init("自动跳过标注的片段", .playback), .init("播放时跳过不喜欢的歌", .playback), .init("记忆长视频播放进度", .playback), .init("播放页底栏", .playback), .init("定时到点后播完这首再停", .playback),
        .init("均衡器", .sound), .init("耳机校正", .sound), .init("音量平衡", .sound),
        .init("歌词翻译", .lyrics), .init("歌词大小", .lyrics), .init("歌名位置显示歌词", .lyrics), .init("锁屏和灵动岛歌词", .lyrics), .init("看歌词时屏幕常亮", .lyrics), .init("歌词来源", .lyrics), .init("自动对齐逐字歌词", .lyrics), .init("始终校准逐字歌词", .lyrics), .init("默认提前显示", .lyrics),
        .init("情绪优先用本机分析", .recommend), .init("不喜欢名单", .dislikes, in: SettingsPage.recommend.title),
        .init("充电时自动预处理", .prepare), .init("由应用渲染", .spatial), .init("摆位", .spatial), .init("按歌校准", .spatial),
        .init("允许听众操作", .together), .init("一起听服务器", .together), .init("朋友看到的名字", .together), .init("重置身份", .together), .init("同一个 Wi-Fi 一起听", .together), .init("微调这台设备的快慢", .together),
        .init("下载音质", .storage), .init("允许用移动网络下载", .storage), .init("同时下载几首", .storage), .init("自动下载喜欢的音乐", .storage), .init("文件名", .storage),
        .init("把歌名、歌词和封面写进文件", .storage), .init("缓存上限", .storage), .init("清除缓存", .storage),
        .init("网易云歌曲收藏同步", .reporting), .init("网易云歌单收藏同步", .reporting),
        .init("自定义代理", .network), .init("绕过系统代理", .network), .init("加密 DNS", .network), .init("局域网 MCP", .network),
        .init("使用地区", .content), .init("启用 YouTube", .content), .init("默认内容语言", .content), .init("默认内容国家或地区", .content), .init("隐藏露骨内容", .content),
        .init("隐藏音乐视频", .content), .init("YouTube 播放源", .content), .init("探索来源顺序", .content),
        .init("导出歌单和听歌记录", .backup), .init("从备份恢复", .backup), .init("导出设置", .backup),
        .init("语言", .general), .init("触感反馈", .general), .init("记录搜索历史", .general), .init("运行日志", .general),
        .init("项目主页", .about), .init("开源许可", .about),
        .init("多设备同步", .sync, in: "账号与数据")
    ]
}
