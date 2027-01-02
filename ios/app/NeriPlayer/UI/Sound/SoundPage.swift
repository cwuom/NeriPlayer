import AVKit
import SwiftUI

/// 音效面板，播放页和设置里打开的是同一个。改动立刻生效
struct SoundSheet: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            SoundPage().toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } } }
        }
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
    }
}

struct SoundPage: View {
    @Environment(\.hasBackdrop) private var hasBackdrop
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var sound = app.sound
        Form {
            Section {
                Toggle("启用音效", isOn: $sound.profile.enabled.animation(Motion.gentle)).font(.headline)
                if sound.savesPerOutput, sound.output.deviceKey != nil {
                    Toggle("为 \(sound.output.name ?? "") 单独保存音效", isOn: Binding(
                        get: { sound.settings.effects.isBound(to: sound.output) },
                        set: { sound.settings.effects.bind(sound.output, $0) }
                    ))
                }
            } footer: { SoundStatusLine() }
            PresetSection()
            Section {
                Toggle("均衡器", isOn: $sound.shape.equalizerEnabled)
                SoundSection(isOn: sound.shape.equalizerEnabled) {
                    EqualizerBoard(levels: $sound.shape.equalizerBandsDb, curve: sound.curve(sound.shape))
                }
            } footer: { Text("上下拖动圆点，左边是低音，右边是高音。双击圆点归零。") }
            Section {
                link("耳机校正", "headphones", correction) { CorrectionPage() }
                link("低音与音色", "dial.medium", changed(\.toneKeys, sound.shape.toneEnabled)) { TonePage() }
                link("声场与空间", "dot.radiowaves.left.and.right", changed(\.spaceKeys, sound.shape.spaceEnabled)) { SpacePage() }
                link("音量与动态", "waveform.path", changed(\.dynamicsKeys, sound.shape.dynamicsEnabled)) { DynamicsPage() }
                link("扬声器优化", "speaker.wave.2", sound.settings.effects.speaker.enabled ? "已打开" : "已关闭") { SpeakerPage() }
            }
            spatial
            SpeedSection()
            Section {
                BalanceRow()
                Toggle("响度均衡", isOn: $sound.settings.levels.animation(Motion.gentle))
                if sound.settings.levels { link("响度细调", "slider.horizontal.2.square", sound.settings.tuning == LevelTuning() ? nil : "已调整") { LevelTuningPage() } }
            } footer: { Text("响度均衡让每首歌听起来差不多响，量过的歌会记住。") }
            Section {
                link("淡入淡出", "chart.line.uptrend.xyaxis", sound.settings.fades.onPlay || sound.settings.fades.onSkip ? "已打开" : "已关闭") { FadePage() }
                link("高级与功耗", "gearshape.2", nil) { SoundAdvancedPage() }
                Toggle(isOn: $sound.settings.mixesWithOthers) { Label("允许与其他应用同时播放", systemImage: "square.on.square") }
            } footer: { Text("同时播放打开后，锁屏和控制中心不会显示播放控制，这是系统的规定。") }
        }
        .navigationTitle("音效")
        .navigationBarTitleDisplayMode(.inline)
    }

    private var spatial: some View {
        Section {
            SpatialSwitch()
            if app.settings.preparing.spreadsSound { link("摆位和强弱", "slider.horizontal.3", app.spatial.taste.isChanged ? "已调整" : nil) { SpatialPage() } }
            link("预处理", "clock.badge.checkmark", nil) { PreparePage() }
        } footer: { Text("人声在前，乐器在四周。没预处理的歌边放边算。") }
        .animation(Motion.gentle, value: app.settings.preparing.spreadsSound)
    }

    private var correction: LocalizedStringResource {
        let shape = app.sound.shape
        guard !shape.parametricBands.isEmpty else { return "没有设置" }
        return shape.parametricEnabled ? "\(shape.parametricBands.count) 个频段" : "已关闭"
    }

    private func changed(_ keys: KeyPath<SoundShape, [Float]>, _ isOn: Bool) -> LocalizedStringResource? {
        guard isOn else { return "已关闭" }
        return app.sound.shape[keyPath: keys] == SoundShape()[keyPath: keys] ? nil : "已调整"
    }

    private func link(_ title: LocalizedStringKey, _ symbol: String, _ value: LocalizedStringResource?, @ViewBuilder destination: @escaping () -> some View) -> some View {
        NavigationLink { destination().pageBackdrop(hasBackdrop) } label: {
            LabeledContent {
                if let value { Text(value) }
            } label: { Label(title, systemImage: symbol) }
        }
    }
}

extension SoundShape {
    var toneKeys: [Float] { [bassDb, bassFrequencyHz, trebleDb, trebleFrequencyHz, virtualBass, warmth, clarity, vocal, vocalRemoval] }
    var spaceKeys: [Float] { [stereoWidth, monoBassHz, mono ? 1 : 0, swapChannels ? 1 : 0, crossfeed, surround, reverb] }
    var dynamicsKeys: [Float] { [compression, outputGainDb, limiterEnabled ? 1 : 0, limiterCeilingDb, limiterReleaseMs] }
}

/// 声音从哪里出来、音效有没有在处理、限幅器刚才动了没有
private struct SoundStatusLine: View {
    @Environment(AppModel.self) private var app
    @State private var limited: Float = 0

    var body: some View {
        let sound = app.sound
        VStack(alignment: .leading, spacing: 3) {
            Text("当前输出：\(outputName)")
            switch sound.status {
            case .off: Text("音效已关闭，声音原样输出")
            case .neutral: Text("现在的设置和原声一样，自动跳过处理来省电")
            case .active:
                if limited < -0.1 {
                    Text("防破音保护刚刚压低了 \(SoundFormat.decibels(limited)) 的峰值")
                } else {
                    Text("正在处理声音")
                }
            }
        }
        .animation(Motion.gentle, value: limited)
        .task(id: sound.status) {
            while !Task.isCancelled, sound.status == .active {
                let now = app.player.isPlaying ? sound.meter.limiterDb : 0
                limited = now < -0.1 ? now : 0
                try? await Task.sleep(for: .seconds(2))
            }
        }
    }

    private var outputName: String {
        let output = app.sound.output
        if output.route != .speaker, let name = output.name { return name }
        return String(localized: output.route.title)
    }
}

extension SoundOutput.Route {
    var title: LocalizedStringResource {
        switch self {
        case .speaker: "扬声器"
        case .wired: "有线耳机"
        case .bluetooth: "蓝牙"
        case .usb: "USB 音频"
        case .hdmi: "HDMI"
        case .other: "其他设备"
        }
    }
}

private struct BalanceRow: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var sound = app.sound
        let balance = sound.settings.balance
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text("左右平衡")
                Spacer()
                if balance != 0 { Button("恢复") { sound.settings.balance = 0 }.font(.subheadline).buttonStyle(.borderless).oneLine() }
            }
            // 靠近中间时吸回正中，不然很难对准
            Slider(value: .init(get: { balance }, set: { sound.settings.balance = abs($0) < 0.06 ? 0 : $0 }), in: -1...1) {
                Text("左右平衡")
            } minimumValueLabel: { Text("左") } maximumValueLabel: { Text("右") }
                .foregroundStyle(.secondary)
        }
    }
}

/// 播放页菜单和音效页里能直接点的几种速度
nonisolated enum PlaybackSpeed {
    static let usual: [Float] = [0.5, 0.75, 0.9, 1, 1.1, 1.25, 1.5, 2]

    /// 菜单里总要有现在用的这一种，不然看不出放的是几倍
    static func choices(with current: Float) -> [Float] { (usual.filter { abs($0 - current) >= 0.01 } + [current]).sorted() }
}

private struct SpeedSection: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var sound = app.sound
        let effects = sound.settings.effects
        Section {
            Toggle("倍速与音调", isOn: $sound.settings.effects.speedEnabled)
            SoundSection(isOn: effects.speedEnabled) {
                SoundSlider(title: "播放速度", value: $sound.settings.effects.storedSpeed, range: SoundEffects.speeds, step: 0.05, standard: 1, format: SoundFormat.multiplier)
            }
            SoundSection(isOn: effects.speedEnabled) {
                ScrollView(.horizontal) {
                    HStack(spacing: 6) {
                        ForEach(PlaybackSpeed.usual, id: \.self) { speed in
                            Chip(title: Text(verbatim: SoundFormat.multiplier(speed)), isSelected: abs(effects.storedSpeed - speed) < 0.01) {
                                withAnimation(Motion.snappy) { sound.settings.effects.storedSpeed = speed }
                            }
                        }
                    }
                }
                .scrollIndicators(.hidden)
                .contentMargins(.horizontal, 20, for: .scrollContent)
                .listRowInsets(.init(top: 8, leading: 0, bottom: 8, trailing: 0))
            }
            SoundSection(isOn: effects.speedEnabled) { Toggle("变调跟随倍速（唱片效果）", isOn: $sound.settings.effects.speedPitchLinked.animation(Motion.gentle)) }
            if !effects.speedPitchLinked {
                SoundSection(isOn: effects.speedEnabled) {
                    SoundSlider(title: "音调", value: $sound.settings.effects.pitchOffset, range: SoundEffects.semitones, step: 0.5) {
                        String(localized: "\(SoundFormat.signed($0)) 个半音")
                    }
                }
            }
        } footer: {
            effects.speedPitchLinked ? Text("加速时声音变尖，减速时变低沉。关闭后可以单独调音调。") : Text("速度和音调各调各的，互不影响。")
        }
    }
}

private struct FadePage: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var sound = app.sound
        Form {
            Section {
                Toggle("开始和暂停时", isOn: $sound.settings.fades.onPlay.animation(Motion.gentle))
                if sound.settings.fades.onPlay {
                    duration("淡入", $sound.settings.fades.playIn)
                    duration("淡出", $sound.settings.fades.playOut)
                }
            }
            Section {
                Toggle("手动切歌时", isOn: $sound.settings.fades.onSkip.animation(Motion.gentle))
                if sound.settings.fades.onSkip {
                    duration("新歌淡入", $sound.settings.fades.skipIn)
                    duration("旧歌淡出", $sound.settings.fades.skipOut)
                }
            } footer: { Text("自动接下一首时始终无缝衔接，不会插进淡入淡出。拔掉耳机时声音会立刻停下。") }
        }
        .navigationTitle("淡入淡出")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func duration(_ title: LocalizedStringResource, _ value: Binding<Double>) -> some View {
        SoundSlider(
            title: title, value: .init(get: { Float(value.wrappedValue / 1000) }, set: { value.wrappedValue = Double($0) * 1000 }),
            range: 0...3, step: 0.1, standard: 0.5
        ) { String(localized: "\($0.formatted(.number.precision(.fractionLength(1)))) 秒") }
    }
}

private struct SoundAdvancedPage: View {
    @Environment(AppModel.self) private var app
    @State private var confirmsReset = false

    var body: some View {
        @Bindable var sound = app.sound
        Form {
            Section {
                Picker("处理模式", selection: $sound.settings.effects.powerMode) {
                    Text("省电").tag("eco")
                    Text("均衡").tag("balanced")
                    Text("高音质").tag("high")
                }
                .pickerStyle(.segmented)
            } header: { Text("处理模式") } footer: { modeNote }
            Section {
                Toggle("自动防破音余量", isOn: $sound.settings.effects.autoHeadroom)
            } footer: { Text("调高某段声音时，整体音量会自动降低一些，防止爆音。建议打开。") }
            Section {
                Toggle("按设备分别保存", isOn: $sound.savesPerOutput)
            } footer: { Text("扬声器、有线耳机、蓝牙各记各的音效，换设备时自动切换。蓝牙、USB 和 HDMI 还能按设备名称单独保存。") }
            Section {
                Button("重置当前音效", role: .destructive) { confirmsReset = true }
                    .confirmationDialog("恢复为原声并清除当前设备的所有调整？", isPresented: $confirmsReset, titleVisibility: .visible) {
                        Button("重置", role: .destructive) { withAnimation(Motion.gentle) { sound.profile = SoundProfile() } }
                    } message: { Text("“我的”里保存的音效不会删除。") }
            }
        }
        .navigationTitle("高级与功耗")
        .navigationBarTitleDisplayMode(.inline)
    }

    private var modeNote: Text {
        switch app.sound.settings.effects.powerMode {
        case "eco": Text("混响和压缩用简化的算法，适合长时间在外面听。")
        case "high": Text("参数变化更细腻，耗电略高。")
        default: Text("音质和耗电平衡，推荐使用。")
        }
    }
}
