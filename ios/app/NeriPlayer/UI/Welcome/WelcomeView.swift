import NeriCore
import SwiftUI

/// 第一次打开时的引导，步骤和安卓一致。同意使用说明以后每一步都能跳过，之后在设置里都能再改
struct WelcomeView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var step = WelcomeStep.hello
    @State private var goesForward = true
    @State private var remaining = Statement.readingSeconds
    @State private var asksAboutAccounts = false
    @State private var isLeaving = false
    /// 折叠屏的外屏又矮又宽，标题收紧一点才放得下
    @State private var isShort = false
    @State private var scroll = ScrollPosition(edge: .top)
    /// 顶上淡出多高。往下滚了才有，不然停在最上面时标题会被切掉一条边
    @State private var fade = 0.0

    /// 只是说明有更新时，看完那一页就回去
    private var steps: [WelcomeStep] { app.settings.hasOnboarded ? [.privacy] : WelcomeStep.allCases }
    private var hasConsented: Bool { app.settings.hasConsented }

    var body: some View {
        VStack(spacing: 0) {
            topBar
            ScrollView {
                page
                    .frame(maxWidth: 560)
                    .padding(.horizontal, 22)
                    .padding(.top, isShort ? 4 : 14)
                    .padding(.bottom, 20)
                    .frame(maxWidth: .infinity)
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollIndicators(.hidden)
            // 平板上内容只占一半高时居中，才不会头重脚轻
            .defaultScrollAnchor(.center, for: .alignment)
            .scrollPosition($scroll)
            .onScrollGeometryChange(for: Double.self) { min(16, max(0, $0.contentOffset.y + $0.contentInsets.top)) } action: { fade = $1 }
            .mask { EdgeFade(top: fade, bottom: 24) }
            // 每一步各有自己的滚动区，换页总是从头看起
            .id(step.page)
            .transition(reduceMotion ? .opacity : .push(from: goesForward ? .trailing : .leading))
            footer
        }
        .onGeometryChange(for: Bool.self) { $0.size.height < 700 } action: { isShort = $0 }
        .background { WelcomeBackdrop(step: step) }
        .overlay { if isLeaving { Confetti().ignoresSafeArea() } }
        .interactiveDismissDisabled()
        .haptic(.selection, trigger: step)
        .haptic(.success, trigger: isLeaving) { _, isLeaving in isLeaving }
        .onAppear {
            if !steps.contains(step) { step = steps[0] }
            #if DEBUG
            // 逐页看外观用：simctl launch … -welcome.step 4
            if let raw = UserDefaults.standard.string(forKey: "welcome.step"), let start = Int(raw).flatMap(WelcomeStep.init) { step = start }
            #endif
        }
        .task(id: step == .privacy && !hasConsented) { await countDown() }
        .alert("尚未连接任何平台", isPresented: $asksAboutAccounts) {
            Button("返回连接", role: .cancel) {}
            Button("仍然继续") { move(1) }
        } message: { Text("没有登录任何平台可能导致搜索、歌单和播放资源访问受限。你可以现在返回连接，也可以继续，之后再到设置中登录。") }
    }

    // MARK: 顶上和底下

    private var topBar: some View {
        HStack(spacing: 12) {
            Button { move(-1) } label: { Image(systemName: "chevron.left").font(.body.weight(.semibold)).frame(width: 40, height: 40).contentShape(.circle) }
                .buttonStyle(.pressable)
                .opacity(step == steps.first ? 0 : 1)
                .disabled(step == steps.first)
                .accessibilityLabel("上一步")
            if steps.count > 1 { ChapterBar(step: step) } else { Spacer() }
            Button("跳过") { go(to: .finish) }
                .font(.subheadline.weight(.medium))
                .frame(minWidth: 40, minHeight: 40)
                .opacity(canSkip ? 1 : 0)
                .disabled(!canSkip)
        }
        .padding(.horizontal, 14)
        .padding(.top, 6)
        .animation(Motion.gentle, value: step)
    }

    private var canSkip: Bool { hasConsented && step != .finish && steps.count > 1 }

    private var footer: some View {
        let waits = step == .privacy && !hasConsented && remaining > 0
        return Button(action: advance) {
            Group {
                switch step {
                case .privacy where waits: Text("请阅读（\(remaining) 秒）").contentTransition(.numericText(countsDown: true))
                case .privacy where !hasConsented: Text("我已阅读并同意")
                case .finish: Text("进入音理音理")
                default: Text("继续")
                }
            }
            .font(.headline)
            .foregroundStyle(waits ? AnyShapeStyle(.secondary) : AnyShapeStyle(app.settings.accent.onColor))
            .frame(maxWidth: 460, minHeight: 52)
            .background {
                // 倒计时的时候按键从左往右填满
                Capsule().fill(.fill.secondary)
                Capsule().fill(.tint).mask(alignment: .leading) {
                    GeometryReader { proxy in Rectangle().frame(width: proxy.size.width * (waits ? 1 - Double(remaining) / Double(Statement.readingSeconds) : 1)) }
                }
                .opacity(waits ? 0.25 : 1)
            }
            .clipShape(.capsule)
            .contentShape(.capsule)
        }
        .buttonStyle(.pressable(0.97))
        .disabled(waits || isLeaving)
        .animation(.linear(duration: 1), value: remaining)
        .animation(Motion.gentle, value: step)
        .padding(.horizontal, 22)
        .padding(.top, 10)
        .padding(.bottom, 14)
    }

    // MARK: 前后走

    private func advance() {
        switch step {
        case .privacy where !hasConsented:
            app.settings.acceptedStatement = Statement.version
            if steps.count > 1 { move(1) }
        case .accounts where !app.settings.content.isInternational && !hasAccount: asksAboutAccounts = true
        case .finish: leave()
        default: move(1)
        }
    }

    /// 登录已失效的不算连上了
    private var hasAccount: Bool {
        [app.accounts.netease, app.accounts.bilibili, app.accounts.youtube].contains { $0?.isExpired == false } || !app.accounts.servers.isEmpty
    }

    private func move(_ offset: Int) {
        guard let index = steps.firstIndex(of: step), steps.indices.contains(index + offset) else { return }
        go(to: steps[index + offset])
    }

    private func go(to target: WelcomeStep) {
        // 彩带已经撒出来、马上就进应用了，这时不再换页
        guard !isLeaving else { return }
        goesForward = target.rawValue > step.rawValue
        withAnimation(Motion.cover) {
            step = target
            scroll.scrollTo(edge: .top)
        }
    }

    private func leave() {
        guard !isLeaving else { return }
        isLeaving = true
        Task {
            // 让彩带先散开一点再进去
            if !reduceMotion { try? await Task.sleep(for: .milliseconds(620)) }
            app.settings.hasOnboarded = true
        }
    }

    private func countDown() async {
        guard step == .privacy, !hasConsented else { return }
        while remaining > 0 {
            try? await Task.sleep(for: .seconds(1))
            guard !Task.isCancelled else { return }
            remaining -= 1
        }
    }

    // MARK: 每一步

    @ViewBuilder
    private var page: some View {
        VStack(alignment: .leading, spacing: isShort ? 18 : 26) {
            if step == .hello {
                WelcomeHero(isShort: isShort)
            } else {
                StepHeader(step: step, isShort: isShort)
            }
            switch step {
            case .hello: HelloStep()
            case .look: LookStep()
            case .privacy: PrivacyStep(hasConsented: hasConsented)
            case .accounts: AccountsStep()
            case .player, .lyrics: PlayerStep(step: step)
            case .ai: ModelsStep()
            case .personalize: PersonalizeStep()
            case .sync: SyncStep()
            case .finish: FinishStep { go(to: $0) }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

enum WelcomeStep: Int, CaseIterable {
    case hello, look, privacy, accounts, player, lyrics, ai, personalize, sync, finish

    /// 播放页和歌词页共用一块预览，两步之间只换里面的内容，不整页推走
    var page: Int { self == .lyrics ? WelcomeStep.player.rawValue : rawValue }

    var chapter: WelcomeChapter {
        switch self {
        case .hello, .look: .look
        case .privacy: .privacy
        case .accounts: .connect
        case .player, .lyrics: .playback
        case .ai: .ai
        case .personalize, .sync: .personalize
        case .finish: .ready
        }
    }

    var symbol: String {
        switch self {
        case .hello: "hand.wave"
        case .look: "paintpalette"
        case .privacy: "lock.shield"
        case .accounts: "link"
        case .player: "play.circle"
        case .lyrics: "quote.bubble"
        case .ai: "waveform"
        case .personalize: "textformat.size"
        case .sync: "arrow.triangle.2.circlepath"
        case .finish: "checkmark.seal"
        }
    }

    var title: LocalizedStringKey {
        switch self {
        case .hello: "欢迎来到音理音理"
        case .look: "选个喜欢的样子"
        case .privacy: "使用说明与隐私"
        case .accounts: "连接平台"
        case .player: "调整播放界面"
        case .lyrics: "预览歌词页"
        case .ai: "让手机听懂歌"
        case .personalize: "调整界面"
        case .sync: "备份与恢复"
        case .finish: "一切就绪"
        }
    }

    var detail: LocalizedStringKey {
        switch self {
        case .hello: "各处的歌，放进一个播放器。免费、开源、没有广告。"
        case .look: "点一下马上就能看到效果。"
        case .privacy: "开始之前，请了解应用如何连接第三方服务、保存数据与请求权限"
        case .accounts: "连上常用的平台，找歌更方便"
        case .player: "选好按键大小，预览会立即反映你的选择"
        case .lyrics: "调好歌词的字号和翻译，预览会立即反映你的选择"
        case .ai: "逐字歌词和人声分离都在本机运行，歌不会上传"
        case .personalize: "选好应用图标、文字大小和背景图，效果马上就能看到"
        case .sync: "选择 GitHub 或 WebDAV 自动同步，也可以随时手动同步"
        case .finish: "你的偏好已经保存，随时可以在设置中再调整"
        }
    }
}

enum WelcomeChapter: Int, CaseIterable {
    case look, privacy, connect, playback, ai, personalize, ready

    var title: LocalizedStringKey {
        switch self {
        case .look: "外观"
        case .privacy: "隐私"
        case .connect: "连接"
        case .playback: "播放"
        case .ai: "AI"
        case .personalize: "个性化"
        case .ready: "就绪"
        }
    }

    var steps: [WelcomeStep] { WelcomeStep.allCases.filter { $0.chapter == self } }
}

// MARK: 外框

/// 一章一格，正在走的那一格宽一些、写着名字，里面有几步就填几分之几
private struct ChapterBar: View {
    let step: WelcomeStep

    var body: some View {
        HStack(spacing: 5) {
            ForEach(WelcomeChapter.allCases, id: \.rawValue) { chapter in
                let isCurrent = chapter == step.chapter
                ZStack {
                    Capsule().fill(.fill.secondary)
                    GeometryReader { proxy in Capsule().fill(.tint).opacity(isCurrent ? 0.22 : 1).frame(width: proxy.size.width * progress(of: chapter)) }
                    if isCurrent {
                        Text(chapter.title).font(.caption.weight(.semibold)).foregroundStyle(.tint).lineLimit(1).fixedSize().padding(.horizontal, 12)
                            .transition(.opacity.combined(with: .scale(scale: 0.8)))
                    }
                }
                .frame(height: isCurrent ? 26 : 6)
                .frame(maxWidth: isCurrent ? nil : 34)
                .fixedSize(horizontal: isCurrent, vertical: false)
            }
        }
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("第 \(step.rawValue + 1) 步 / 共 \(WelcomeStep.allCases.count) 步")
    }

    private func progress(of chapter: WelcomeChapter) -> Double {
        guard chapter == step.chapter else { return chapter.rawValue < step.chapter.rawValue ? 1 : 0 }
        let steps = chapter.steps
        return Double((steps.firstIndex(of: step) ?? 0) + 1) / Double(steps.count)
    }
}

/// 很淡的两团主题色，每走一步慢慢换个位置；设了背景图就铺背景图
private struct WelcomeBackdrop: View {
    let step: WelcomeStep
    @Environment(AppModel.self) private var app

    var body: some View {
        let progress = Double(step.rawValue) / Double(WelcomeStep.allCases.count - 1)
        ZStack {
            Color(.systemGroupedBackground)
            if let image = app.wallpaper.image {
                Color.clear.overlay { Image(uiImage: image).resizable().scaledToFill().opacity(app.settings.look.wallpaperOpacity) }.clipped().transition(.opacity)
            } else {
                blob(at: .init(x: 0.1 + progress * 0.8, y: 0.02 + 0.1 * sin(progress * .pi)), opacity: 0.14)
                blob(at: .init(x: 0.95 - progress * 0.8, y: 0.9 - 0.12 * sin(progress * .pi)), opacity: 0.1)
            }
        }
        .ignoresSafeArea()
        .animation(.smooth(duration: 1.1), value: step)
        .accessibilityHidden(true)
    }

    private func blob(at center: UnitPoint, opacity: Double) -> some View {
        GeometryReader { proxy in
            let side = max(proxy.size.width, proxy.size.height)
            Circle()
                .fill(RadialGradient(colors: [app.accentColor.opacity(opacity), .clear], center: .center, startRadius: 0, endRadius: side * 0.45))
                .frame(width: side * 0.9, height: side * 0.9)
                .position(x: proxy.size.width * center.x, y: proxy.size.height * center.y)
        }
    }
}

private struct WelcomeHero: View {
    let isShort: Bool
    @State private var isShown = false

    var body: some View {
        let icon: CGFloat = isShort ? 56 : 76
        VStack(spacing: isShort ? 10 : 14) {
            Image("Icon\(AppIconChoice.current.rawValue)").resizable().frame(width: icon, height: icon)
                .clipShape(.rect(cornerRadius: icon * 0.23, style: .continuous))
                .shadow(color: .black.opacity(0.16), radius: 16, y: 8)
                .scaleEffect(isShown ? 1 : 0.6)
                .opacity(isShown ? 1 : 0)
                .accessibilityHidden(true)
            VStack(spacing: 8) {
                Text(WelcomeStep.hello.title).font(isShort ? .title.weight(.bold) : .largeTitle.weight(.bold))
                Text(WelcomeStep.hello.detail).font(.subheadline).foregroundStyle(.secondary)
            }
            .multilineTextAlignment(.center)
            .offset(y: isShown ? 0 : 14)
            .opacity(isShown ? 1 : 0)
        }
        .frame(maxWidth: .infinity)
        .onAppear { withAnimation(Motion.cover) { isShown = true } }
    }
}

private struct StepHeader: View {
    let step: WelcomeStep
    let isShort: Bool
    @State private var isShown = false

    var body: some View {
        HStack(alignment: .center, spacing: 16) {
            Image(systemName: step.symbol)
                .font(.system(size: isShort ? 20 : 25, weight: .semibold))
                .contentTransition(.symbolEffect(.replace))
                .symbolEffect(.bounce, value: isShown)
                .foregroundStyle(.tint)
                .frame(width: isShort ? 46 : 58, height: isShort ? 46 : 58)
                .background(.tint.opacity(0.13), in: .rect(cornerRadius: isShort ? 14 : 18, style: .continuous))
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 4) {
                Text(step.title).font(isShort ? .title3.weight(.bold) : .title2.weight(.bold))
                Text(step.detail).font(.subheadline).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            }
            .contentTransition(.opacity)
            Spacer(minLength: 0)
        }
        .onAppear { isShown = true }
        .onChange(of: step) { isShown.toggle() }
    }
}

/// 引导里的一张卡片
struct WelcomeCard<Content: View>: View {
    var title: LocalizedStringKey?
    var detail: LocalizedStringKey?
    @ViewBuilder let content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            if let title {
                VStack(alignment: .leading, spacing: 3) {
                    Text(title).font(.headline)
                    if let detail { Text(detail).font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }
                }
            }
            content
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color(.secondarySystemGroupedBackground), in: .rect(cornerRadius: 22, style: .continuous))
    }
}

/// 卡片里带图标、标题和说明的一行
struct WelcomeRow<Trailing: View>: View {
    let symbol: String
    let title: Text
    var detail: Text?
    @ViewBuilder var trailing: Trailing

    var body: some View {
        HStack(spacing: 14) {
            Image(systemName: symbol).font(.body.weight(.medium)).foregroundStyle(.tint).frame(width: 36, height: 36).background(.tint.opacity(0.12), in: .circle).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                title.foregroundStyle(Color.primary)
                if let detail { detail.font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true) }
            }
            .multilineTextAlignment(.leading)
            Spacer(minLength: 0)
            trailing
        }
        .contentShape(.rect)
    }
}
