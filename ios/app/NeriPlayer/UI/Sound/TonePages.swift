import SwiftUI

struct TonePage: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var sound = app.sound
        let shape = sound.shape
        let isReplaced = app.isReplacedBySpatialAudio
        Form {
            Section { Toggle("启用音色调节", isOn: $sound.shape.toneEnabled) } footer: { SectionSwitchNote() }
            SoundSection(isOn: shape.toneEnabled) {
                Section {
                    SoundSection(isOn: !isReplaced) {
                        SoundSlider(title: "低音量感", value: $sound.shape.bassDb, range: -12...12, step: 0.5, format: SoundFormat.decibels)
                        SoundSlider(title: "低音范围", note: "数值越低越偏向下潜的“轰”，越高越偏向鼓点的“咚”", value: $sound.shape.bassFrequencyHz, range: 40...250, step: 5, standard: 100, format: SoundFormat.frequency)
                        SoundSlider(title: "虚拟低音", note: "用谐波让耳朵“脑补”出低音，小耳机和手机外放也能听出下潜", value: $sound.shape.virtualBass)
                        if shape.virtualBass > 0 {
                            SoundSlider(title: "虚拟低音频率", value: $sound.shape.virtualBassFrequencyHz, range: 50...200, step: 5, standard: 100, format: SoundFormat.frequency)
                        }
                    }
                } header: { Text("低音") } footer: { if isReplaced { Text("空间音频播放时暂停使用") } }
                Section("高音") {
                    SoundSlider(title: "高音亮度", value: $sound.shape.trebleDb, range: -12...12, step: 0.5, format: SoundFormat.decibels)
                    SoundSlider(title: "高音范围", value: $sound.shape.trebleFrequencyHz, range: 2000...14_000, step: 250, standard: 8000, format: SoundFormat.frequency)
                }
                Section("音色润色") {
                    SoundSlider(title: "温暖度", note: "模拟电子管和黑胶的柔和厚实感，减少刺耳", value: $sound.shape.warmth)
                    SoundSlider(title: "清晰度", note: "增强高频明亮感和空气感", value: $sound.shape.clarity)
                    if shape.clarity > 0 {
                        SoundSlider(title: "清晰度范围", value: $sound.shape.clarityFrequencyHz, range: 2000...10_000, step: 250, standard: 5000, format: SoundFormat.frequency)
                    }
                    SoundSlider(title: "人声突出", note: "增强中置声音的清晰度", value: $sound.shape.vocal)
                    SoundSlider(title: "消除人声（伴奏模式）", note: "削弱中间的人声方便跟唱，不同歌曲效果有差异", value: $sound.shape.vocalRemoval)
                }
            }
        }
        .navigationTitle("低音与音色")
        .navigationBarTitleDisplayMode(.inline)
        .animation(Motion.gentle, value: shape.virtualBass > 0)
        .animation(Motion.gentle, value: shape.clarity > 0)
    }
}

struct SpacePage: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var sound = app.sound
        let shape = sound.shape
        let isReplaced = app.isReplacedBySpatialAudio
        Form {
            Section { Toggle("启用空间效果", isOn: $sound.shape.spaceEnabled) } footer: {
                if isReplaced { Text("空间音频播放时暂停使用") } else { SectionSwitchNote() }
            }
            SoundSection(isOn: shape.spaceEnabled && !isReplaced) {
                Section {
                    SoundSlider(title: "立体声宽度", note: "100% 是原来的宽度，0% 是单声道", value: $sound.shape.stereoWidth, range: 0...2, standard: 1)
                    SoundSlider(title: "3D 环绕", note: "让声音延伸到头部以外，更有包围感", value: $sound.shape.surround)
                    SoundSlider(title: "耳机交叉馈送", note: "让耳机听起来像面前的音箱，长时间听更不累", value: $sound.shape.crossfeed)
                }
                Section {
                    SoundSlider(title: "混响", note: "加入房间回声，数值越大越像身处大厅", value: $sound.shape.reverb)
                    if shape.reverb > 0 {
                        SoundSlider(title: "房间大小", value: $sound.shape.reverbRoom, standard: 0.5)
                        SoundSlider(title: "回声明亮度", value: .init(get: { 1 - sound.shape.reverbDamping }, set: { sound.shape.reverbDamping = 1 - $0 }), standard: 0.5)
                        SoundSlider(title: "回声延迟", value: $sound.shape.reverbPreDelayMs, range: 0...100, step: 1, standard: 10, format: SoundFormat.milliseconds)
                    }
                }
                Section {
                    SoundSlider(
                        title: "低频居中", note: "把这个频率以下的低音合到中间，低音更集中有力",
                        value: .init(get: { sound.shape.monoBassHz }, set: { sound.shape.monoBassHz = $0 < 40 ? 0 : $0 }), range: 0...250, step: 10
                    ) { $0 < 40 ? String(localized: "已关闭") : SoundFormat.frequency($0) }
                }
            }
            SoundSection(isOn: shape.spaceEnabled) {
                Section {
                    Toggle("单声道", isOn: $sound.shape.mono)
                    Toggle("左右声道互换", isOn: $sound.shape.swapChannels)
                } footer: { Text("只戴一只耳机时可以打开单声道，两边的声音都听得到。") }
            }
        }
        .navigationTitle("声场与空间")
        .navigationBarTitleDisplayMode(.inline)
        .animation(Motion.gentle, value: shape.reverb > 0)
    }
}

private extension AppModel {
    /// 宽度、环绕、混响和低音都由空间音频决定。单声道和左右互换优先于空间音频，打开时不算
    var isReplacedBySpatialAudio: Bool { spatial.isSpreading && !sound.remixesChannels }
}

struct DynamicsPage: View {
    @Environment(AppModel.self) private var app
    @State private var showsDetails = false

    var body: some View {
        @Bindable var sound = app.sound
        let shape = sound.shape
        Form {
            Section { Toggle("启用动态处理", isOn: $sound.shape.dynamicsEnabled) } footer: { Text("关闭后压缩和额外音量按原声处理，仍保留默认的防破音保护。") }
            SoundSection(isOn: shape.dynamicsEnabled) {
                Section {
                    SoundSlider(title: "动态压缩", note: "让小声更清楚、大声不刺耳，适合夜间、通勤和嘈杂环境", value: $sound.shape.compression)
                    if shape.compressorEnabled {
                        Toggle("显示专业参数", isOn: $showsDetails.animation(Motion.gentle))
                        if showsDetails {
                            SoundSlider(title: "开始压缩的音量（阈值）", value: $sound.shape.compressorThresholdDb, range: -50...0, step: 0.5, standard: -18, format: SoundFormat.decibels)
                            SoundSlider(title: "压缩强度（比率）", value: $sound.shape.compressorRatio, range: 1...20, step: 0.1, standard: 2, format: SoundFormat.ratio)
                            SoundSlider(title: "反应速度（启动）", value: $sound.shape.compressorAttackMs, range: 0.5...100, step: 0.5, standard: 10, format: SoundFormat.milliseconds)
                            SoundSlider(title: "恢复速度（释放）", value: $sound.shape.compressorReleaseMs, range: 20...1000, step: 10, standard: 150, format: SoundFormat.milliseconds)
                            SoundSlider(title: "过渡柔和度（拐点）", value: $sound.shape.compressorKneeDb, range: 0...18, step: 0.5, standard: 6, format: SoundFormat.decibels)
                            SoundSlider(title: "补回音量", value: $sound.shape.compressorMakeupDb, range: 0...18, step: 0.5, format: SoundFormat.decibels)
                        }
                    }
                }
                Section {
                    SoundSlider(title: "额外音量", note: "声音太小时可以加一点，防破音会自动保护", value: $sound.shape.outputGainDb, range: -12...12, step: 0.5, format: SoundFormat.decibels)
                    Toggle("防破音（限幅器）", isOn: $sound.shape.limiterEnabled.animation(Motion.gentle))
                    if shape.limiterEnabled {
                        SoundSlider(title: "峰值上限", value: $sound.shape.limiterCeilingDb, range: -6...0, step: 0.1, standard: -1, format: SoundFormat.decibels)
                        SoundSlider(title: "恢复时间", value: $sound.shape.limiterReleaseMs, range: 20...500, step: 10, standard: 80, format: SoundFormat.milliseconds)
                    }
                } footer: { Text("峰值超过上限时自动压低，避免爆音。") }
            }
        }
        .navigationTitle("音量与动态")
        .navigationBarTitleDisplayMode(.inline)
        .animation(Motion.gentle, value: shape.compressorEnabled)
    }
}

struct SpeakerPage: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var sound = app.sound
        let speaker = sound.settings.effects.speaker
        Form {
            Section {
                Toggle("启用外放优化", isOn: .init(get: { speaker.enabled }, set: { enable($0) }))
            } footer: { note }
            SoundSection(isOn: speaker.enabled) {
                Section("扬声器类型") {
                    Picker("扬声器类型", selection: $sound.settings.effects.speaker.size) {
                        Text("手机").tag("phone")
                        Text("平板").tag("tablet")
                        Text("大音箱").tag("large")
                    }
                    .pickerStyle(.segmented)
                }
                Section {
                    SoundSlider(title: "低音补偿", note: "用谐波补回小喇叭发不出的低音", value: $sound.settings.effects.speaker.bassHarmonics, standard: 0.5)
                    SoundSlider(title: "响亮度", note: "分频段压缩，声音更大更饱满且不容易破音", value: $sound.settings.effects.speaker.loudness, standard: 0.4)
                    SoundSlider(title: "清晰度", value: $sound.settings.effects.speaker.clarity, standard: 0.3)
                    SoundSlider(title: "立体声扩展", value: $sound.settings.effects.speaker.stereoExpand, standard: 0.3)
                    SoundSlider(
                        title: "低频保护", note: "滤掉扬声器发不出的超低频，减少破音和振动杂音",
                        value: .init(get: { speaker.protectionHz }, set: { sound.settings.effects.speaker.protectionHz = $0 < 40 ? 0 : $0 }), range: 0...400, step: 10
                    ) { $0 < 40 ? String(localized: "自动") : SoundFormat.frequency($0) }
                }
            }
        }
        .navigationTitle("扬声器优化")
        .navigationBarTitleDisplayMode(.inline)
    }

    /// 总开关关着时外放优化也不生效，打开时顺带打开它。平板第一次打开就选对类型
    private func enable(_ isOn: Bool) {
        let sound = app.sound
        if isOn, sound.settings.effects.speaker == SpeakerTuning(), UIDevice.current.userInterfaceIdiom == .pad { sound.settings.effects.speaker.size = "tablet" }
        sound.settings.effects.speaker.enabled = isOn
        if isOn { sound.settings.effects.update(for: SoundOutput()) { $0.enabled = true } }
    }

    private var note: Text {
        let effects = app.sound.settings.effects
        if effects.speaker.enabled, !effects.profile(for: SoundOutput()).enabled { return Text("音效总开关已关闭，优化暂不生效") }
        if effects.speaker.enabled, app.sound.output.route != .speaker { return Text("当前不是扬声器输出，优化暂不生效") }
        return Text("只在自带扬声器外放时生效，插上耳机或连接蓝牙会自动停用。")
    }
}

private struct SectionSwitchNote: View {
    var body: some View { Text("关闭后这一部分按原声处理，已有的调节会保留。") }
}
