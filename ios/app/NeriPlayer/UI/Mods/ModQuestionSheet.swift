import NeriCore
import SwiftUI

/// 模组弹窗所在的那一层。样子由应用来画，并且始终写明来自哪个模组，模组没法装成应用自己的提示
struct ModQuestionHost: View {
    let model: ModsModel
    @State private var sheet: ModQuestion?
    @State private var card: ModQuestion?
    /// 升起来过、还没确定已经收起的面板
    @State private var raised: [ModQuestion] = []
    @State private var work: ModWork?

    var body: some View {
        GeometryReader { proxy in
            ZStack {
                if card != nil || work != nil {
                    Color.black.opacity(0.32).ignoresSafeArea().transition(.opacity).onTapGesture { card?.dismiss() }.accessibilityHidden(true)
                }
                if let card {
                    ModDialogCard(question: card, room: proxy.size).id(card.id).transition(Self.pop)
                } else if let work {
                    ModWorkCard(work: work, room: proxy.size).id(ObjectIdentifier(work)).transition(Self.pop)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .sheet(item: $sheet, onDismiss: settle) { question in
            if question.kind == .dialog { ModDialogSheet(question: question) } else { ModQuestionSheet(question: question) }
        }
        // 这些话是应用说的，模组改不了
        .alert(haltedTitle, isPresented: .init(get: { model.halted != nil }, set: { _ in }), presenting: model.halted) { news in
            Button("知道了") { model.haltedSeen(news) }
        } message: { news in
            Text(verbatim: Self.explained(news))
        }
        .onAppear(perform: follow)
        .onChange(of: model.question, follow)
        .onChange(of: model.work.map(ObjectIdentifier.init), follow)
    }

    private var haltedTitle: Text {
        let names = model.halted?.names ?? []
        return names.count == 1 ? Text("已停用「\(names[0])」") : Text("已停用几个模组")
    }

    private static func explained(_ news: ModHaltNews) -> String {
        [
            news.names.count > 1 ? news.names.joined(separator: "\n") : nil,
            String(localized: "它短时间内多次出错：没有响应、占用过多内存或者崩溃，所以先把它关掉了。"),
            String(localized: "设置和数据都还在，可以在设置 → 模组里重新打开，最好等作者更新以后再开。")
        ].compactMap { $0 }.joined(separator: "\n\n")
    }

    private static let pop = AnyTransition.scale(scale: 0.92).combined(with: .opacity)

    /// 面板收起来了。模组可能已经接着问了下一句，只算收起的那一张没有回答；答过的再说一次不起作用
    private func settle() {
        for question in raised where question !== sheet { question.dismiss() }
        raised.removeAll { $0 !== sheet }
    }

    /// 问话的时候进度先让开
    private func follow() {
        let question = model.question, isCard = question.map { $0.kind == .dialog && !$0.isSheet } == true
        sheet = isCard ? nil : question
        if let sheet, !raised.contains(where: { $0 === sheet }) { raised.append(sheet) }
        withAnimation(.spring(duration: 0.34, bounce: 0.16)) {
            card = isCard ? question : nil
            work = question == nil ? model.work : nil
        }
    }
}

extension ModQuestion: @retroactive Identifiable {
    public var id: ObjectIdentifier { ObjectIdentifier(self) }
}

private struct ModQuestionSheet: View {
    let question: ModQuestion
    @Environment(AppModel.self) private var app
    @State private var height: CGFloat = 320
    /// 弹窗可能正好出现在用户要点的地方，头一小会儿不收“同意”和“不再提示”
    @State private var isReady = false

    private var isConsent: Bool { question.kind == .grantRight || question.kind == .turnOnOption }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                VStack(alignment: .leading, spacing: 4) {
                    title.font(.title3.weight(.semibold))
                    // 这两种的标题里已经写了是哪个模组
                    if !isConsent { Label("来自模组「\(question.modName)」", systemImage: "puzzlepiece.extension").font(.footnote).foregroundStyle(.secondary) }
                }
                if isConsent { ModWishView(question: question) } else if !message.isEmpty {
                    Text(verbatim: message).font(question.kind == .openPage ? .callout.monospaced() : .body).textSelection(.enabled).fixedSize(horizontal: false, vertical: true)
                }
                if let warning { Label(String(localized: warning), systemImage: "exclamationmark.triangle").font(.subheadline).foregroundStyle(.orange) }
                if isConsent, !question.reason.isEmpty { ModWords(label: "模组的说明", words: question.reason) }
                if isConsent { Text(question.canMute ? "选“不再提示”以后，要到这个模组的详情页里才能打开" : "以后随时可以在这个模组的详情页里更改").font(.footnote).foregroundStyle(.secondary) }
                if !question.lines.isEmpty { songs }
                buttons
            }
            .padding(22)
            .frame(maxWidth: 560, alignment: .leading)
            .frame(maxWidth: .infinity)
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
        }
        .scrollBounceBehavior(.basedOnSize)
        .task {
            try? await Task.sleep(for: .milliseconds(500))
            isReady = true
        }
        .presentationDetents([.height(min(height + 12, 640)), .large])
        .presentationDragIndicator(.visible)
    }

    private var title: Text {
        let count = question.lines.count
        return switch question.kind {
        case .openPage: Text("要打开这个网页吗")
        case .removeFromPlaylist: Text("从「\(question.title)」移出 \(count) 首歌？")
        case .unlike: count == 1 ? Text("取消喜欢这首歌？") : Text("取消喜欢这 \(count) 首歌？")
        case .grantRight: Text("模组「\(question.modName)」想要一项权限")
        case .turnOnOption: Text("模组「\(question.modName)」想打开它的一个选项")
        case .deletePlaylist: Text("删除歌单「\(question.title)」？")
        case .deleteDownloads: Text("删除 \(count) 首下载的歌曲？")
        case .startDownloads: Text("下载 \(count) 首歌？")
        default: Text(verbatim: question.title)
        }
    }

    private var message: String { question.message }

    private var warning: LocalizedStringResource? {
        switch question.kind {
        case .removeFromPlaylist, .unlike: "会直接改动你的\(modPlatformName(question.platform))账号，应用没法替你恢复"
        case .deletePlaylist: "里面有 \(Int(question.count)) 首歌。其他同步的设备上也会删除，已经下载的文件会留着"
        case .deleteDownloads: "文件会从这台设备上删掉，不能恢复"
        default: nil
        }
    }

    /// 每条只占一行，名字再长也不会把别的挤出去。可能有上千条，看得到的才画
    private var songs: some View {
        LazyVStack(alignment: .leading, spacing: 8) {
            ForEach(Array(question.lines.enumerated()), id: \.offset) { Text(verbatim: $0.element).font(.subheadline).lineLimit(1) }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(.fill.quaternary, in: .rect(cornerRadius: 14, style: .continuous))
    }

    private var buttons: some View {
        VStack(spacing: 10) {
            HStack(spacing: 12) {
                Button { question.dismiss() } label: { cancelText.frame(maxWidth: .infinity).padding(.vertical, 6) }.buttonStyle(.bordered)
                Button { question.confirm() } label: { confirmText.fontWeight(.semibold).frame(maxWidth: .infinity).padding(.vertical, 6) }
                    .buttonStyle(.borderedProminent)
                    .tint(isDestructive ? .red : app.accentColor)
                    .disabled(isConsent && !isReady)
            }
            .buttonBorderShape(.capsule)
            if question.canMute { Button("不再提示") { question.mute() }.font(.subheadline).disabled(!isReady).padding(.vertical, 4) }
        }
    }

    private var isDestructive: Bool { [.removeFromPlaylist, .unlike, .deletePlaylist, .deleteDownloads].contains(question.kind) }

    private var cancelText: Text {
        if !question.cancelLabel.isEmpty { return Text(verbatim: question.cancelLabel) }
        return isConsent ? Text("拒绝") : Text("取消")
    }

    private var confirmText: Text {
        if !question.confirmLabel.isEmpty { return Text(verbatim: question.confirmLabel) }
        return switch question.kind {
        case .openPage: Text("打开")
        case .removeFromPlaylist: Text("移出")
        case .unlike: Text("取消喜欢")
        case .grantRight, .turnOnOption: Text("同意")
        case .deletePlaylist, .deleteDownloads: Text("删除")
        case .startDownloads: Text("下载歌曲")
        default: Text("确定")
        }
    }
}

/// 模组想要的那一项。权限的名字和说明是应用写的，选项的是模组写的
private struct ModWishView: View {
    let question: ModQuestion

    var body: some View {
        if let right = ModRightText(rawValue: question.right) {
            HStack(alignment: .top, spacing: 14) {
                Image(systemName: right.symbol).font(.title3).foregroundStyle(.tint).frame(width: 30)
                VStack(alignment: .leading, spacing: 4) {
                    Text(right.title).font(.headline)
                    Text(right.detail(hosts: question.lines)).font(.subheadline).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }
            }
        } else {
            ModWords(label: "模组自己写的选项", words: [question.title, question.message].filter { !$0.isEmpty }.joined(separator: "\n"))
        }
    }
}

/// 模组自己写的文字，一定写明是谁说的
private struct ModWords: View {
    let label: LocalizedStringKey
    let words: String

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label).font(.caption.weight(.medium)).foregroundStyle(.secondary)
            Text(verbatim: words).font(.subheadline).fixedSize(horizontal: false, vertical: true)
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(.fill.quaternary, in: .rect(cornerRadius: 14, style: .continuous))
    }
}
