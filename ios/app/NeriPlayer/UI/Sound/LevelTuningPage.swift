import NeriCore
import SwiftUI

/// 响度均衡的细调：最多拉高多少，每种音源各补多少
struct LevelTuningPage: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var sound = app.sound
        Form {
            Section {
                Picker("最多拉高", selection: $sound.settings.tuning.maxBoost) {
                    ForEach(LevelTuning.boosts, id: \.self) { value in
                        if value == 0 { Text("只压低，不拉高").tag(value) } else { Text(verbatim: "\(value) dB").tag(value) }
                    }
                }
                .pickerStyle(.navigationLink)
            } footer: { Text("偏轻的歌最多拉高多少。拉得越高，安静的歌底噪也越明显。") }
            Section {
                row("网易云音乐", $sound.settings.tuning.netease)
                row("哔哩哔哩", $sound.settings.tuning.bilibili)
                if app.settings.content.usesYouTube { row("YouTube Music", $sound.settings.tuning.youtube) }
                row("本地和音乐服务器", $sound.settings.tuning.others)
            } header: { Text("各音源的补偿") } footer: { Text("觉得哪个平台总是偏响或偏轻，就在这里补一点。自动换源以后按实际在放的音源算。") }
            Section {
                Button("恢复默认") { withAnimation(Motion.gentle) { sound.settings.tuning = LevelTuning() } }.disabled(sound.settings.tuning == LevelTuning())
            }
        }
        .navigationTitle("响度细调")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func row(_ title: LocalizedStringKey, _ value: Binding<Int>) -> some View {
        Stepper(value: value, in: LevelTuning.offsets) {
            LabeledContent(title) {
                Text(verbatim: value.wrappedValue == 0 ? "0 dB" : "\(value.wrappedValue > 0 ? "+" : "−")\(abs(value.wrappedValue)) dB")
                    .monospacedDigit().contentTransition(.numericText(value: Double(value.wrappedValue)))
            }
        }
        .animation(Motion.snappy, value: value.wrappedValue)
        .haptic(.selection, trigger: value.wrappedValue)
    }
}
