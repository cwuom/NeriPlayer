import NeriCore
import SwiftUI

/// 听歌识曲。没认出来时圈在页面中间偏上，认出来之后升到顶部，整页换成那首歌的颜色
struct RecognitionPage: View {
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var isPicking = false

    private var ears: RecognitionModel { app.recognition }

    var body: some View {
        let isFound = ears.best != nil
        GeometryReader { page in
            let isWide = page.size.width >= 720 || page.size.height < 420 && page.size.width >= 600
            let size = StageSize(listening: isWide
                ? min(StageSize.largest, page.size.width * 0.42, page.size.height * 0.92)
                : min(StageSize.largest, page.size.width * 0.88, page.size.height * 0.5))
            let stage = SoundStage(ears: ears, size: size, open: isFound ? 1 : 0, action: press).modifier(HeadShake(trouble: ears.state.trouble))
            Group {
                if isWide {
                    HStack(spacing: 24) {
                        stage.frame(maxWidth: .infinity, maxHeight: .infinity)
                        ScrollView {
                            VStack(spacing: 20) { words; controls }.frame(maxWidth: .infinity, minHeight: page.size.height)
                        }
                        .scrollBounceBehavior(.basedOnSize)
                    }
                    .padding(.horizontal, 24)
                } else {
                    ScrollView {
                        VStack(spacing: 0) {
                            // 圈下面的文字和底部的选项大约要这么高
                            stage.padding(.top, isFound ? 0 : max(0, (page.size.height - size.listening - 250) * 0.62))
                            words
                            Spacer(minLength: 16)
                            controls
                        }
                        .frame(maxWidth: .infinity, minHeight: page.size.height)
                    }
                    .scrollBounceBehavior(.basedOnSize)
                }
            }
            .background { light(page.size, isWide: isWide) }
        }
        // 封面弹出来时略微冲过头，收回去时不弹
        .animation(isFound && !reduceMotion ? .spring(response: 0.46, dampingFraction: 0.72) : Motion.gentle, value: isFound)
        .animation(Motion.gentle, value: ears.state.step)
        .navigationTitle("听歌识曲")
        .toolbar {
            // 和探索页的入口同一个位置、同一个图标，结果再长也点得到
            if isFound { ToolbarItem(placement: .topBarTrailing) { Button("再听一首", systemImage: "waveform.badge.magnifyingglass", action: start) } }
        }
        .tint(ears.accent ?? app.accentColor)
        .haptic(.success, trigger: isFound) { !$0 && $1 }
        .fileImporter(isPresented: $isPicking, allowedContentTypes: [.audio, .movie]) { app.hear($0) }
        .onAppear { ears.appeared() }
        .onDisappear { ears.disappeared() }
        .onChange(of: scenePhase) { _, phase in if phase == .background { ears.covered() } }
        // 播放页盖上来时这一页不算消失，但停止按钮已经看不见了
        .onChange(of: router.showsPlayer) { _, isCovered in if isCovered { ears.covered() } }
    }

    /// 从舞台中间散开的一层很淡的主题色
    private func light(_ size: CGSize, isWide: Bool) -> some View {
        Rectangle()
            .fill(.tint)
            .mask {
                RadialGradient(
                    stops: [.init(color: .black.opacity(0.17), location: 0), .init(color: .black.opacity(0.08), location: 0.45), .init(color: .clear, location: 1)],
                    center: UnitPoint(x: isWide ? 0.25 : 0.5, y: isWide ? 0.5 : 0.36), startRadius: 0, endRadius: max(size.width, size.height * 0.6)
                )
            }
            .ignoresSafeArea()
            .allowsHitTesting(false)
    }

    private func press() {
        if let best = ears.best { app.play(best) } else if ears.state.isRunning { ears.stop() } else { start() }
    }

    private func start() { if ears.source == .file { isPicking = true } else { ears.listen() } }

    @ViewBuilder
    private var words: some View {
        if ears.best == nil {
            HearingCaption(state: ears.state, source: ears.source).transition(.blurReplace)
        } else {
            HeardSongs(songs: ears.state.songs).transition(.blurReplace)
        }
    }

    private var controls: some View {
        VStack(spacing: 16) {
            Picker("从哪里听", selection: Binding { ears.source } set: { ears.choose($0) }) {
                Text("麦克风").tag(RecognitionModel.Source.microphone)
                Text("文件").tag(RecognitionModel.Source.file)
            }
            .pickerStyle(.segmented)
            .disabled(ears.state.isRunning)
            if ears.best == nil {
                BalancedText { Text("录音只留在这台设备上。发给网易云的只有算出来的声音指纹，不带你的账号。").font(.caption).foregroundStyle(.secondary) }
                    .transition(.blurReplace)
            }
        }
        .frame(maxWidth: 440)
        .padding(.horizontal, 20)
        .padding(.bottom, 20)
    }
}

extension AppModel {
    /// 挑来的文件。没拿到就说一声，不然点了像没有反应
    func hear(_ picked: Result<URL, any Error>) { do { recognition.read(try picked.get()) } catch { report(error) } }

    /// 放听出来的歌，原来的播放列表留着
    func play(_ heard: SongGuess) { perform { [self] in try await player.playNow { try await recognition.adopt(heard) } } }
}

/// 没认出来时轻轻摇一下头
private struct HeadShake: ViewModifier {
    let trouble: HearingTrouble?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var shakes = 0

    func body(content: Content) -> some View {
        content
            .keyframeAnimator(initialValue: 0.0, trigger: shakes) { view, offset in view.offset(x: offset) } keyframes: { _ in
                CubicKeyframe(-9, duration: 0.07)
                CubicKeyframe(7.6, duration: 0.09)
                CubicKeyframe(-4.5, duration: 0.09)
                CubicKeyframe(2, duration: 0.09)
                CubicKeyframe(0, duration: 0.12)
            }
            .onChange(of: trouble) { _, trouble in if trouble != nil, !reduceMotion { shakes += 1 } }
    }
}

/// 圈下面的两行字。只有一句说明时字小一级，它通常比较长
private struct HearingCaption: View {
    let state: HearingState
    let source: RecognitionModel.Source
    @Environment(\.openURL) private var openURL

    var body: some View {
        VStack(spacing: 8) {
            if let explanation {
                BalancedText { Text(explanation).font(.headline) }.id(String(localized: explanation)).transition(.blurReplace)
                if state.trouble == .noPermission {
                    Button("去系统设置") { openURL(URL(string: UIApplication.openSettingsURLString)!) }.buttonStyle(.bordered).buttonBorderShape(.capsule).padding(.top, 6).oneLine()
                }
            } else {
                Text(title).font(.title2.bold()).id(String(localized: title)).transition(.blurReplace)
                BalancedText { Text(source == .file ? "只用开头一分钟。" : "把手机靠近声源。NeriPlayer 正在放歌的话会先暂停。").font(.subheadline).foregroundStyle(.secondary) }
            }
        }
        .multilineTextAlignment(.center)
        .frame(maxWidth: 340)
        .padding(.horizontal, 28)
        // 听的时候眼睛多半不在屏幕上，进展要念出来
        .onChange(of: String(localized: explanation ?? title)) { _, words in AccessibilityNotification.Announcement(words).post() }
    }

    private var title: LocalizedStringResource {
        switch state.step {
        case .waiting: "等待声音…"
        case .listening: "正在听…"
        case .matching: "正在识别…"
        default: source == .file ? "选择音频或视频文件" : "点一下开始听"
        }
    }

    private var explanation: LocalizedStringResource? {
        if let song = state.unplayable { return "这是《\(song)》，但网易云和 B 站都没有能播放的版本。" }
        return switch state.trouble {
        case .noMatch: "没认出来。靠近声源，或者等到副歌再试一次。"
        case .silent: "麦克风没有听到声音，可能正被其他应用占用。"
        case .busy: "短时间内试得太多了，等一分钟再试。"
        case .unavailable: "识别服务没有回应，检查网络后再试。"
        case .microphoneFailed: "录音中断了，再试一次。"
        case .fileUnreadable: "这个文件里读不出声音。"
        case .noPermission: "听歌识曲需要麦克风权限，可以在系统设置里允许。"
        default: nil
        }
    }
}
