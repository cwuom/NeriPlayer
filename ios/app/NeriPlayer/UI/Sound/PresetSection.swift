import SwiftUI

/// 预设音效：风格、音色、场景、设备，还有自己保存的
struct PresetSection: View {
    @Environment(AppModel.self) private var app
    @State private var category = SoundModel.Category.style
    @State private var asksName = false
    @State private var asksCode = false
    @State private var text = ""

    var body: some View {
        let sound = app.sound
        let selected = sound.profile.enabled ? sound.profile.presetId : ""
        Section {
            Picker("预设音效", selection: $category.animation(Motion.gentle)) {
                ForEach(SoundModel.Category.allCases) { Text($0.title).tag($0) }
            }
            .pickerStyle(.segmented)
            .listRowSeparator(.hidden, edges: .bottom)
            if category == .mine {
                mine(selected)
            } else {
                FlowLayout(spacing: 8) {
                    ForEach(sound.presets.filter { $0.category == category }) { preset in
                        Chip(title: Text(SoundPresetName.title(preset.id)), isSelected: selected == preset.id) {
                            withAnimation(Motion.gentle) { sound.choose(preset.id, preset.shape) }
                        }
                    }
                }
                .padding(.vertical, 4)
            }
        } header: { Text("预设音效") } footer: {
            if selected == SoundProfile.custom { Text("现在是你自己调的声音，可以在“我的”里保存下来。") }
        }
        .onAppear {
            if sound.profile.presetId.hasPrefix("user_") { category = .mine } else if let preset = sound.presets.first(where: { $0.id == selected }) { category = preset.category }
        }
        .alert("保存为我的音效", isPresented: $asksName) {
            TextField("例如：通勤耳机", text: $text)
            Button("取消", role: .cancel) {}
            Button("保存") {
                guard hasRoom() else { return }
                // 没起名字也别白存，先给一个能认的
                let name = text.trimmed.isEmpty ? String(localized: "我的音效 \(sound.settings.effects.userPresets.count + 1)") : text
                if sound.save(name: name, sound.shape) { app.show("已保存") }
            }
        }
        .alert("导入分享码", isPresented: $asksCode) {
            TextField("粘贴别人分享给你的音效代码", text: $text)
            Button("取消", role: .cancel) {}
            Button("导入") {
                guard hasRoom() else { return }
                if let name = sound.importShared(text) { app.show("已保存“\(name)”") } else { app.show("无法识别这段音效代码", symbol: "exclamationmark.triangle") }
            }
        }
    }

    @ViewBuilder
    private func mine(_ selected: String) -> some View {
        let sound = app.sound
        ForEach(sound.settings.effects.userPresets) { preset in
            Button {
                withAnimation(Motion.gentle) { sound.choose(preset.id, preset.sound) }
            } label: {
                HStack {
                    Text(verbatim: preset.name).foregroundStyle(Color.primary)
                    Spacer()
                    if selected == preset.id { Image(systemName: "checkmark").fontWeight(.semibold) }
                }
                .contentShape(.rect)
            }
            .contextMenu {
                Button("复制分享码", systemImage: "doc.on.doc") { copy(preset) }
                Button("删除", systemImage: "trash", role: .destructive) { delete(preset) }
            }
            .swipeActions {
                Button("删除", systemImage: "trash", role: .destructive) { delete(preset) }
                Button("复制分享码", systemImage: "doc.on.doc") { copy(preset) }.tint(.accentColor)
            }
        }
        Button("保存现在的声音", systemImage: "plus.circle") { text = ""; asksName = true }
        Button("导入分享码", systemImage: "square.and.arrow.down") { text = ""; asksCode = true }
    }

    private func hasRoom() -> Bool {
        guard app.sound.settings.effects.userPresets.count >= SavedPreset.limit else { return true }
        app.show("最多存 \(SavedPreset.limit) 个，先删掉一个再存", symbol: "exclamationmark.triangle")
        return false
    }

    private func delete(_ preset: SavedPreset) {
        let sound = app.sound
        let index = sound.settings.effects.userPresets.firstIndex { $0.id == preset.id } ?? 0
        withAnimation(Motion.gentle) { sound.delete(preset) }
        app.show("已删除“\(preset.name)”", symbol: "trash", action: .init(title: "撤销") {
            withAnimation(Motion.gentle) { sound.settings.effects.userPresets.insert(preset, at: min(index, sound.settings.effects.userPresets.count)) }
        })
    }

    private func copy(_ preset: SavedPreset) {
        UIPasteboard.general.string = app.sound.shareCode(preset)
        app.show("已复制音效分享码")
    }
}

private extension SoundModel.Category {
    var title: LocalizedStringResource {
        switch self {
        case .style: "风格"
        case .tone: "音色"
        case .scene: "场景"
        case .device: "设备"
        case .mine: "我的"
        }
    }
}

enum SoundPresetName {
    static func title(_ id: String) -> LocalizedStringResource {
        switch id {
        case "flat": "原声"
        case "pop": "流行"
        case "rock": "摇滚"
        case "classical": "古典"
        case "jazz": "爵士"
        case "electronic": "电子"
        case "hip_hop": "嘻哈"
        case "rnb": "R&B"
        case "folk": "民谣"
        case "metal": "金属"
        case "acg": "二次元"
        case "piano": "钢琴"
        case "vocal_boost": "人声增强"
        case "bass_boost": "低音增强"
        case "deep_bass": "超重低音"
        case "treble_boost": "高音增强"
        case "warm": "温暖黑胶"
        case "live": "现场演唱会"
        case "concert_hall": "音乐厅"
        case "cinema": "影院"
        case "surround_3d": "3D 环绕"
        case "karaoke": "K 歌伴奏"
        case "night": "深夜模式"
        case "spoken": "有声书 / 播客"
        case "loudness_max": "响度最大化"
        case "headphone_hifi": "耳机 Hi-Fi"
        case "studio": "录音棚监听"
        case "car": "车载"
        case "small_speaker": "小音箱"
        default: "自己调"
        }
    }

    /// 设置首页那一行显示的名字
    static func summary(_ sound: SoundModel) -> Text {
        let profile = sound.profile
        guard profile.enabled else { return Text("已关闭") }
        if let mine = sound.settings.effects.userPresets.first(where: { $0.id == profile.presetId }) { return Text(verbatim: mine.name) }
        return Text(title(profile.presetId))
    }
}
