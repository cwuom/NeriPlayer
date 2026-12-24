import SwiftUI

/// 使用说明与隐私。章节和安卓一致，只有和系统有关的几条按 iOS 的实际情况写
enum Statement {
    /// 内容有实质变化时加一，用户会再看到一次
    static let version = 1
    static let updated = DateComponents(calendar: .init(identifier: .gregorian), year: 2026, month: 12, day: 23).date ?? .distantPast
    /// 至少看这么久才能点同意
    static let readingSeconds = 5

    struct Point: Identifiable {
        let symbol: String
        let title: LocalizedStringKey
        let detail: LocalizedStringKey
        var id: String { symbol }
    }

    struct Section: Identifiable {
        let id: Int
        let title: LocalizedStringKey
        let paragraphs: [LocalizedStringKey]
        /// 只有一段时不加圆点
        var isList: Bool { paragraphs.count > 1 }
    }

    static let summary = [
        Point(symbol: "square.stack.3d.up", title: "内容来自第三方", detail: "NeriPlayer 用于浏览和播放你主动访问的平台内容，不托管音视频文件。"),
        Point(symbol: "iphone", title: "数据默认留在设备", detail: "设置、历史、下载记录、崩溃报告和本地诊断默认保存在设备中，不用于广告或行为画像。"),
        Point(symbol: "arrow.triangle.2.circlepath", title: "同步由你决定", detail: "启用同步、一起听或自建服务后，选中的数据才会发送。"),
        Point(symbol: "hand.raised", title: "权限按需申请", detail: "系统授权只会在你点按后出现，可以跳过，之后也能随时修改。")
    ]

    static let sections = [
        Section(id: 1, title: "软件与内容范围", paragraphs: [
            "NeriPlayer 是本地优先的音视频播放器，用于整合和播放你主动访问的第三方平台内容、你配置的自建或局域网音乐服务，以及设备中的本地文件。应用不会托管、上传或分发音视频文件；在线播放、搜索、登录和下载会直接连接相应平台或你选择的服务。"
        ]),
        Section(id: 2, title: "版权与合法使用", paragraphs: [
            "可播放内容的版权及相关权益归原作者、权利人或对应平台所有。",
            "你应确认访问、下载、分享或使用内容的来源合法，并具备必要的使用权限。",
            "请勿利用本应用侵犯第三方内容、商标、隐私或其他合法权益。",
            "因你的访问、下载、分享或传播行为产生的风险，应由你依适用法律自行承担。"
        ]),
        Section(id: 3, title: "第三方平台与账号", paragraphs: [
            "平台登录、Cookie、播放地址和内容元数据受对应第三方平台的条款与隐私政策约束；登录凭据只保存在本机，用于向对应平台发起请求。",
            "第三方服务的可用性、内容、接口和地区限制可能随时变化，应用不对此作出保证。",
            "歌词匹配、封面获取和视频片段跳过等辅助功能，会把歌曲名、歌手或视频编号等必要信息发送给相应服务（如 LRCLIB、酷狗歌词、AMLL TTML DB、BSBsb 片段数据库），用于返回匹配结果。",
            "启用第三方账号或自建服务前，请自行阅读并确认其服务条款与隐私政策。",
            "播放记录同步为可选功能，默认关闭；开启后，你收听的网易云音乐歌曲与哔哩哔哩视频的编号、收听时长和播放进度，会以你的登录身份发送给对应平台，计入其听歌记录或观看历史；网易云的记录归在以设备类型（如 iPhone）命名的播放设备下，设备 ID 由登录态和该名称生成，不读取硬件标识。"
        ]),
        Section(id: 4, title: "本地数据、诊断与同步", paragraphs: [
            "播放历史、收藏、设置、下载任务、收听统计和本地诊断默认保存在你的设备中。",
            "崩溃报告和日志只保存在本机，不会自动上传；只有你主动复制、导出或分享时，相关内容才会离开设备。",
            "GitHub 和 WebDAV 同步均为可选功能；启用后，选中的同步数据会发送至你配置的仓库或服务器。",
            "一起听默认连接 NeriPlayer 一起听服务，也可以切换为自建服务；加入房间后，昵称、播放状态和曲目信息会在房间成员之间同步。",
            "人声分离、逐字对齐和情绪识别都在本机计算，歌曲不会上传；只有下载模型时才会连接 GitHub。"
        ]),
        Section(id: 5, title: "权限与设备功能", paragraphs: [
            "锁屏和灵动岛上的歌词使用系统的实时活动，默认关闭，开启后也可以在系统设置里随时关掉。",
            "本地网络权限用于连接同一网络里的音乐服务器和一起听；拒绝后，在线播放和下载不受影响。",
            "相册权限只用于把封面和歌词图片存进相册；选背景图时用的是系统的选图界面，应用看不到其他照片。",
            "你可以跳过非必要权限，并在之后通过功能入口或系统设置修改授权。",
            "本版本未接入第三方广告、行为分析或用户画像 SDK。",
            "第三方平台和你配置的同步服务可能按照各自政策处理访问日志或账户数据。",
            "下载的歌保存在应用自己的文件夹里，不会上传到开发者控制的内容服务器。",
            "涉及账号、凭据或私有数据的操作由你主动发起；请妥善保护设备与同步服务账户。",
            "本说明的更新时间见页面顶部，并会随功能与数据处理方式变化而修订。"
        ]),
        Section(id: 6, title: "免责声明与责任限制", paragraphs: [
            "应用按“现状”和“可用”状态提供，不承诺不中断、无错误或适用于特定目的。",
            "在适用法律允许的范围内，开发者不对使用应用、第三方服务或下载内容造成的直接或间接损失承担责任。",
            "上述限制不影响适用法律不得排除或限制的权利。"
        ]),
        Section(id: 7, title: "地区和服务条款", paragraphs: [
            "你应遵守所在地法律及所使用平台的服务条款。部分内容、平台或功能可能因地区、网络、账户状态或平台策略不可用。"
        ]),
        Section(id: 8, title: "说明更新", paragraphs: [
            "本说明可能随功能、数据处理方式或法律要求更新。更新版本会在应用中展示，继续使用前请重新阅读。"
        ]),
        Section(id: 9, title: "确认使用", paragraphs: [
            "继续使用即表示你已阅读并理解本说明。若不同意，请停止使用应用和相关功能。"
        ])
    ]
}

/// 完整说明，引导里和“关于”里都能看
struct StatementPage: View {
    var body: some View {
        List {
            ForEach(Statement.sections) { section in
                Section(section.title) {
                    VStack(alignment: .leading, spacing: 12) {
                        ForEach(section.paragraphs.indices, id: \.self) { index in
                            HStack(alignment: .firstTextBaseline, spacing: 10) {
                                if section.isList { Circle().fill(.tint).frame(width: 5, height: 5).alignmentGuide(.firstTextBaseline) { $0[.bottom] + 3 }.accessibilityHidden(true) }
                                Text(section.paragraphs[index]).fixedSize(horizontal: false, vertical: true)
                            }
                        }
                    }
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .textSelection(.enabled)
                    .padding(.vertical, 4)
                }
                .headerProminence(.increased)
            }
        }
        .safeAreaInset(edge: .top) {
            Text("更新于 \(Statement.updated.formatted(date: .long, time: .omitted))").font(.footnote).foregroundStyle(.secondary).padding(.vertical, 6)
        }
        .navigationTitle("使用说明与隐私")
        .navigationBarTitleDisplayMode(.inline)
    }
}
