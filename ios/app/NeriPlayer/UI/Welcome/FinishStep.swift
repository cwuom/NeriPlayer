import NeriCore
import SwiftUI

// MARK: 在本机运行的两个模型

/// 给歌词对上逐字时间，和把人声从歌里分出来。下载在后台进行，不用停在这一页等
struct ModelsStep: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var settings = app.settings
        VStack(alignment: .leading, spacing: 14) {
            WelcomeCard {
                Toggle(isOn: $settings.lyrics.alignsWords) {
                    WelcomeRow(symbol: "text.word.spacing", title: Text("自动对齐逐字歌词").font(.headline), detail: Text("播放时在本机听歌，给没有逐字时间的歌词补上")) {}
                }
                .onChange(of: settings.lyrics.alignsWords) { app.aligner.settingChanged() }
                SweepDemo(isWordByWord: settings.lyrics.alignsWords)
                if settings.lyrics.alignsWords, !app.aligner.installer.isInstalled {
                    ModelDownload(installer: app.aligner.installer, preparing: "正在准备模型，马上就好", tooSlow: "这台设备算不过来，用不了逐字对齐").transition(.opacity)
                }
            }
            WelcomeCard {
                WelcomeRow(symbol: "music.microphone", title: Text("人声分离").font(.headline), detail: Text("把人声调小或关掉，跟着伴奏唱")) {
                    if app.vocals.installer.isInstalled { Image(systemName: "checkmark.circle.fill").foregroundStyle(.tint) }
                }
                VocalDemo()
                if !app.vocals.installer.isInstalled {
                    ModelDownload(installer: app.vocals.installer, preparing: "正在准备模型，马上就好", tooSlow: "这台设备算不过来，用不了卡拉 OK")
                }
            }
            Text("下载在后台进行，不用在这里等。以后在设置的“歌词”和播放页的“卡拉 OK”里开关或删除").font(.footnote).foregroundStyle(.secondary)
        }
        .animation(Motion.gentle, value: settings.lyrics.alignsWords)
    }
}

/// 一句歌词：关着时整行一起亮，打开后跟着唱到的字一个个亮
struct SweepDemo: View {
    let isWordByWord: Bool
    var isRunning = true
    var alignment = Alignment.center
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    private static let seconds = 3.6

    var body: some View {
        Ticking(isRunning: isRunning && isWordByWord && !reduceMotion) { date in
            let time = date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: Self.seconds)
            line.textRenderer(WordHighlighter(time: isWordByWord && !reduceMotion ? time : .infinity))
        }
        .font(.title2.weight(.bold))
        .lineLimit(1)
        .minimumScaleFactor(0.5)
        .foregroundStyle(isWordByWord ? AnyShapeStyle(.tint) : AnyShapeStyle(.primary))
        .frame(maxWidth: .infinity, minHeight: 44, alignment: alignment)
        .accessibilityHidden(true)
    }

    private var line: Text {
        let text = String(localized: "晚风吹过安静的街")
        // 按词分的语言一次亮一个词，中文一次亮一个字
        let parts = text.contains(" ") ? text.split(separator: " ").map { $0 + " " } : text.map { String($0) }
        let step = Self.seconds * 0.72 / Double(max(1, parts.count))
        return parts.enumerated().reduce(Text(verbatim: "")) { result, item in
            let start = step * Double(item.offset)
            return Text("\(result)\(Text(verbatim: item.element).customAttribute(WordTime(start: start, end: start + step)))")
        }
    }
}

/// 两排跳动的音量条：上面是人声，过一会儿收下去，只剩伴奏
struct VocalDemo: View {
    var isRunning = true
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    private static let seconds = 5.0

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            lane("人声", isVocal: true)
            lane("伴奏", isVocal: false)
        }
        .accessibilityHidden(true)
    }

    private func lane(_ title: LocalizedStringKey, isVocal: Bool) -> some View {
        HStack(spacing: 12) {
            Text(title).font(.caption.weight(.medium)).foregroundStyle(.secondary).frame(width: 52, alignment: .leading).lineLimit(1).minimumScaleFactor(0.7)
            Ticking(every: 1.0 / 30, isRunning: isRunning && !reduceMotion) { date in
                let time = date.timeIntervalSinceReferenceDate, part = time.truncatingRemainder(dividingBy: Self.seconds) / Self.seconds
                let volume = isVocal ? Self.volume(part) : 1
                Canvas { context, size in
                    let count = max(1, Int(size.width / 7))
                    for index in 0..<count {
                        let phase = Double(index) * (isVocal ? 0.61 : 0.43) + time * (isVocal ? 5.2 : 3.1)
                        let height = max(3, size.height * abs(sin(phase) * cos(phase * 0.37 + Double(index))) * volume)
                        let bar = CGRect(x: Double(index) * 7, y: (size.height - height) / 2, width: 4, height: height)
                        context.fill(Path(roundedRect: bar, cornerRadius: 2), with: .style(isVocal ? AnyShapeStyle(.tint.opacity(0.3 + 0.7 * volume)) : AnyShapeStyle(.secondary)))
                    }
                }
            }
            .frame(height: 26)
        }
    }

    /// 前四成照唱，接着淡下去，最后再回来
    private static func volume(_ part: Double) -> Double {
        switch part {
        case ..<0.4: 1
        case ..<0.5: 1 - (part - 0.4) * 10
        case ..<0.9: 0
        default: (part - 0.9) * 10
        }
    }
}

// MARK: 完成

struct FinishStep: View {
    /// 点一下选过的内容，回到那一步去改
    let edit: (WelcomeStep) -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let settings = app.settings
        VStack(alignment: .leading, spacing: 16) {
            Text("你的选择").font(.headline)
            HStack(spacing: 10) {
                tile("使用地区", Text(settings.content.isInternational ? "海外" : "中国大陆"), symbol: "map", step: .hello)
                tile("主题色", Text(settings.look.followsCover ? "跟随封面" : settings.accent.title), symbol: "paintpalette", step: .look)
                tile("播放页背景", Text(settings.look.playerBackground.title), symbol: "waveform.path", step: .look)
            }
            .fixedSize(horizontal: false, vertical: true)
            downloads
            PrepareCard()
            Text("接下来可以试试").font(.headline)
            WelcomeCard {
                tip("play.circle", "正在播放", "点底下的迷你播放器打开播放页，按键那一排可以在封面、歌词和队列之间切换")
                tip("quote.bubble", "歌词", "点一句就跳到那里，还能看翻译、调快慢、做成图片分享")
                tip("checklist", "多选", "歌单里点“多选”再选歌，一起播放、收藏、下载或移除")
                tip("arrow.down.circle", "下载与本地音乐", "下载的歌没有网络也能听；自己的音频文件在“媒体库 → 本地文件”里导入")
                tip("person.2", "一起听", "在播放页的菜单里创建房间，与朋友同步歌曲、进度和播放模式")
                tip("list.bullet", "播放队列", "在播放页打开队列可以查看、拖动调整顺序，长按底栏能换成你常用的按键", isLast: true)
            }
        }
        .animation(Motion.gentle, value: pending.map(\.received))
    }

    private struct Pending: Identifiable {
        let id: String
        let title: LocalizedStringKey
        let received: Int64
        let total: Int64
    }

    private var pending: [Pending] {
        var list: [Pending] = []
        if case .downloading(let received, let total) = app.aligner.installer.state { list.append(.init(id: "words", title: "自动对齐逐字歌词", received: received, total: total)) }
        if case .downloading(let received, let total) = app.vocals.installer.state { list.append(.init(id: "vocals", title: "人声分离", received: received, total: total)) }
        return list
    }

    @ViewBuilder
    private var downloads: some View {
        if !pending.isEmpty {
            WelcomeCard(title: "模型还在下载", detail: "进入应用后会继续，下载好就能用") {
                ForEach(pending) { item in
                    HStack(spacing: 12) {
                        Text(item.title).font(.subheadline)
                        ProgressView(value: Double(item.received), total: Double(max(1, item.total)))
                    }
                }
            }
            .transition(.opacity)
        }
    }

    private func tile(_ title: LocalizedStringKey, _ value: Text, symbol: String, step: WelcomeStep) -> some View {
        Button { edit(step) } label: {
            VStack(alignment: .leading, spacing: 8) {
                Image(systemName: symbol).font(.body.weight(.semibold)).foregroundStyle(.tint).frame(width: 34, height: 34).background(.tint.opacity(0.13), in: .circle)
                // 有的语言这几个字很长。占两行，下面的几个选择仍然对齐
                Text(title).font(.caption).foregroundStyle(.secondary).lineLimit(2).minimumScaleFactor(0.85).multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                value.font(.subheadline.weight(.semibold)).foregroundStyle(Color.primary)
                    .lineLimit(typeSize.isAccessibilitySize ? 3 : 1).minimumScaleFactor(typeSize.isAccessibilitySize ? 0.6 : 0.7).multilineTextAlignment(.leading)
            }
            .padding(13)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .background(Color(.secondarySystemGroupedBackground), in: .rect(cornerRadius: 20, style: .continuous))
        }
        .buttonStyle(.pressable(0.96))
        .accessibilityHint("点一下去修改")
    }

    @ViewBuilder
    private func tip(_ symbol: String, _ title: LocalizedStringKey, _ detail: LocalizedStringKey, isLast: Bool = false) -> some View {
        WelcomeRow(symbol: symbol, title: Text(title), detail: Text(detail)) {}
        if !isLast { Divider() }
    }
}

/// 提前把歌下载好、算好。会用流量和空间，所以只推荐，由用户自己打开。
/// 只能放在同步和恢复之后：自动下载开着时，恢复进来的收藏全算新加的，几千首会不问就下载
private struct PrepareCard: View {
    @Environment(AppModel.self) private var app
    @State private var free: Int64?
    /// 比停止自动下载的线高一倍，否则刚推荐完下几首就停了
    private static let recommended = DownloadSettings.spareBytes * 2

    var body: some View {
        @Bindable var settings = app.settings
        WelcomeCard(title: "提前准备好歌曲") {
            note.font(.footnote)
            Toggle(isOn: $settings.download.autoFavorites) { row("自动下载喜欢的音乐", "点了喜欢的歌，连着 Wi‑Fi 时自己存下来。") }
            Divider()
            Toggle(isOn: $settings.preparing.isAutomatic) { row("充电时自动预处理", "充电并连接 Wi-Fi 时自动分析情绪，开着逐字歌词和空间音频时也会提前算好。几乎不占空间。") }
        }
        .task { free = await Task.detached(priority: .utility) { DownloadSettings.freeBytes }.value }
    }

    @ViewBuilder
    private var note: some View {
        if let free, free != .max {
            let size = free.formatted(.byteCount(style: .file))
            if free >= Self.recommended {
                Text("还有 \(size) 空间，推荐开启").fontWeight(.medium).foregroundStyle(.tint)
            } else if free < DownloadSettings.spareBytes {
                Text("剩余 \(size)，不足 32 GB 时不会自动下载").foregroundStyle(.secondary)
            } else {
                Text("先下载好、算好，播放时不用等").foregroundStyle(.secondary)
            }
        } else {
            Text("先下载好、算好，播放时不用等").foregroundStyle(.secondary)
        }
    }

    private func row(_ title: LocalizedStringKey, _ detail: LocalizedStringKey) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).font(.headline)
            Text(detail).font(.footnote).foregroundStyle(.secondary)
        }
    }
}

/// 进入应用前从底下散开的一把彩带
struct Confetti: View {
    @Environment(AppModel.self) private var app
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var began = Date.now

    private struct Piece {
        let angle = Double.random(in: -0.88 * .pi ... -0.12 * .pi)
        let speed = Double.random(in: 0.45...1.2)
        let spin = Double.random(in: -2...2)
        let size = CGSize(width: .random(in: 5...9), height: .random(in: 8...14))
        let tone = Int.random(in: 0..<4)
    }

    @State private var pieces = (0..<44).map { _ in Piece() }

    var body: some View {
        if !reduceMotion {
            let accent = app.accentColor, colors = [accent, accent.opacity(0.6), .orange, .pink]
            TimelineView(.animation) { timeline in
                let part = min(1, timeline.date.timeIntervalSince(began) / 1.15)
                Canvas { context, size in
                    let origin = CGPoint(x: size.width / 2, y: size.height * 0.92), travel = 1 - (1 - part) * (1 - part)
                    for piece in pieces {
                        let distance = piece.speed * min(size.width, size.height) * 0.9 * travel
                        var layer = context
                        layer.opacity = 1 - part * part
                        layer.translateBy(x: origin.x + cos(piece.angle) * distance, y: origin.y + sin(piece.angle) * distance + size.height * 0.32 * part * part)
                        layer.rotate(by: .radians(piece.spin * 2 * .pi * part))
                        let box = CGRect(x: -piece.size.width / 2, y: -piece.size.height / 2, width: piece.size.width, height: piece.size.height)
                        layer.fill(Path(roundedRect: box, cornerRadius: 2), with: .color(colors[piece.tone]))
                    }
                }
            }
            .allowsHitTesting(false)
            .accessibilityHidden(true)
        }
    }
}
