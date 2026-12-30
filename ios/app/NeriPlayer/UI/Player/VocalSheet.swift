import SwiftUI

/// 播放页上的卡拉 OK 按钮：点一下开关，长按调响度
struct VocalToolButton: View {
    let show: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.controlScale) private var scale

    var body: some View {
        let vocals = app.vocals
        let isBusy = vocals.isOn && (vocals.report.phase == .preparing || vocals.report.phase == .catchingUp)
        Image(systemName: vocals.isOn && vocals.isBlocked ? "microphone.slash" : vocals.isOn ? "music.microphone.circle.fill" : "music.microphone")
            .font(.system(size: (vocals.isOn && !vocals.isBlocked ? 21 : 17) * scale, weight: .medium))
            .contentTransition(.symbolEffect(.replace))
            .symbolEffect(.pulse, isActive: isBusy)
            .foregroundStyle(.white.opacity(vocals.isOn ? 1 : 0.6))
            .frame(width: 44, height: 40)
            .contentShape(.rect)
            .onTapGesture { tap() }
            .onLongPressGesture { show() }
            .haptic(.selection, trigger: vocals.isOn)
            .accessibilityElement()
            .accessibilityLabel("卡拉 OK")
            .accessibilityAddTraits(vocals.isOn ? [.isButton, .isSelected] : .isButton)
            .accessibilityAction { tap() }
            .accessibilityAction(named: "调整卡拉 OK") { show() }
    }

    private func tap() {
        guard app.vocals.toggle() else { return show() }
        guard app.vocals.isOn, !app.vocals.settings.hintSeen else { return }
        app.vocals.settings.hintSeen = true
        app.show("长按按钮可以调响度", symbol: "music.microphone")
    }
}

/// 卡拉 OK 面板：开关、两路响度、处理情况和模型
struct VocalSheet: View {
    @Environment(AppModel.self) private var app
    /// 很浅的主题色上白字看不清
    @Environment(\.onAccent) private var onAccent
    @Environment(\.dismiss) private var dismiss
    @State private var confirmsRemoval = false

    var body: some View {
        @Bindable var vocals = app.vocals
        NavigationStack {
            Form {
                Section { hero }
                if vocals.installer.model != nil {
                    mixer
                    status
                    model
                } else {
                    setup
                }
            }
            .animation(Motion.gentle, value: vocals.installer.state)
            .navigationTitle("卡拉 OK")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } } }
        }
        .presentationDetents([.fraction(0.72), .large])
        .presentationDragIndicator(.visible)
    }

    private var hero: some View {
        let vocals = app.vocals
        return Toggle(isOn: .init(get: { vocals.isOn }, set: { value in withAnimation(Motion.gentle) { vocals.set(isOn: value) } })) {
            HStack(spacing: 14) {
                Image(systemName: "music.microphone")
                    .font(.system(size: 20, weight: .medium))
                    .symbolEffect(.pulse, isActive: vocals.isOn && vocals.report.phase == .preparing)
                    .foregroundStyle(vocals.isOn ? AnyShapeStyle(onAccent) : AnyShapeStyle(.secondary))
                    .frame(width: 46, height: 46)
                    .background(vocals.isOn ? AnyShapeStyle(.tint) : AnyShapeStyle(.fill.tertiary), in: .circle)
                VStack(alignment: .leading, spacing: 2) {
                    Text("人声和伴奏分开调").font(.headline)
                    Text(summary).font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true).contentTransition(.opacity)
                }
            }
        }
        .disabled(vocals.installer.model == nil)
        .padding(.vertical, 4)
    }

    private var summary: LocalizedStringKey {
        let vocals = app.vocals
        guard vocals.installer.model != nil else { return "需要先下载模型" }
        guard vocals.isOn else { return "开启后可以单独调整人声和伴奏" }
        if vocals.settings.isOriginal { return "两路都是原始响度，与原曲相同" }
        return switch vocals.report.phase {
        case .off where !app.player.hasSong: "放一首歌就能听到效果"
        case .off, .preparing: "正在准备，先播放原声"
        case .catchingUp: "处理速度暂时跟不上，先播放原声"
        case .active: "人声 \(SoundFormat.percent(vocals.settings.vocal))，伴奏 \(SoundFormat.percent(vocals.settings.accompaniment))"
        case .blocked(.format): "这首歌的采样率或声道数不受支持，正在播放原声"
        case .blocked(.load): "模型载入失败，请在下方删除后重新下载"
        case .blocked(.storage): "存储空间不够，存不下分离结果，正在播放原声"
        case .blocked(.hot): "设备过热，已暂停分离，降温后自动恢复"
        case .blocked(.mismatch): "人声和这首歌对不齐，正在播放原声，跳到别处会再试"
        }
    }

    private var mixer: some View {
        @Bindable var vocals = app.vocals
        return Section {
            LevelBar(title: "人声", symbol: "person.wave.2", value: $vocals.settings.vocal)
            LevelBar(title: "伴奏", symbol: "music.note", value: $vocals.settings.accompaniment)
            HStack(spacing: 8) {
                ForEach(VocalPreset.allCases) { preset in
                    let isOn = vocals.preset == preset
                    Button { withAnimation(Motion.snappy) { vocals.choose(preset) } } label: {
                        Text(preset.title).font(.subheadline.weight(.medium)).lineLimit(1).minimumScaleFactor(0.7)
                            .foregroundStyle(isOn ? AnyShapeStyle(onAccent) : AnyShapeStyle(.primary))
                            .frame(maxWidth: .infinity, minHeight: 34)
                            .background(isOn ? AnyShapeStyle(.tint) : AnyShapeStyle(.fill.tertiary), in: .capsule)
                    }
                    .buttonStyle(.pressable)
                    .accessibilityAddTraits(isOn ? .isSelected : [])
                }
            }
            .haptic(.selection, trigger: vocals.preset)
        }
        .listRowSeparator(.hidden)
        .disabled(!vocals.isOn)
        .opacity(vocals.isOn ? 1 : 0.5)
    }

    private var status: some View {
        @Bindable var vocals = app.vocals
        let report = vocals.report
        return Section {
            LabeledContent("正在使用") {
                if vocals.installer.model?.files.chip == .neural { Text("神经网络芯片") } else { Text("图形芯片") }
            }
            LabeledContent("处理速度") {
                if report.reused { Text("使用已保存的结果") }
                else if report.speed > 0 { Text("\(report.speed.formatted(.number.precision(.fractionLength(report.speed < 10 ? 1 : 0)))) 倍实时") }
                else { Text("播放时显示") }
            }
            LabeledContent("已处理好") { if vocals.isOn, report.ahead > 0 { Text("提前 \(Int(report.ahead)) 秒") } else { Text(verbatim: "–") } }
            Toggle("保留分离结果", isOn: $vocals.settings.keeps)
        } header: { Text("处理") } footer: {
            VStack(alignment: .leading, spacing: 4) {
                Text("重播同一首歌时直接使用，不再计算，也更省电。最多占用 1 GB 缓存空间，存储空间紧张时会更少，关闭后立即删除。")
                if vocals.installer.model?.files.chip == .graphics { Text("这台设备只能用图形芯片，锁屏后系统不让它工作，所以会趁打开应用时先把整首歌处理完。") }
            }
        }
        .monospacedDigit()
    }

    private var model: some View {
        Section {
            LabeledContent("人声分离模型", value: app.vocals.installer.bytes.formatted(.byteCount(style: .file, spellsOutZero: false)))
            Button("删除模型", role: .destructive) { confirmsRemoval = true }
                .confirmationDialog("删除人声分离模型？", isPresented: $confirmsRemoval, titleVisibility: .visible) {
                    Button("删除", role: .destructive) { app.vocals.installer.remove() }
                } message: { Text("以后要用时需要重新下载。") }
        } footer: { Text("分离在本机完成，不上传音频。模型按 CC BY-NC-SA 4.0 提供，只能用于非商业用途。") }
    }

    private var setup: some View {
        let installer = app.vocals.installer
        return Section {
            VStack(alignment: .leading, spacing: 12) {
                Text("下载人声分离模型").font(.headline)
                Text("分离在本机完成，不上传音频。模型只需下载一次，之后离线也能用。").font(.subheadline).foregroundStyle(.secondary)
                ModelDownload(installer: installer, preparing: "正在为这台设备准备模型，第一次要一两分钟", tooSlow: "这台设备算不过来，用不了人声分离")
            }
            .padding(.vertical, 6)
        } footer: { Text("模型按 CC BY-NC-SA 4.0 提供，只能用于非商业用途。") }
    }
}

/// 一根又粗又好拖的响度条，数字和图标都在条子里。拖到 100% 附近会吸住
private struct LevelBar: View {
    let title: LocalizedStringKey
    let symbol: String
    @Binding var value: Float
    @State private var start: Float?
    private static let range = VocalSettings.range

    var body: some View {
        GeometryReader { proxy in
            let width = proxy.size.width, fraction = CGFloat(value / Self.range.upperBound)
            ZStack(alignment: .leading) {
                Rectangle().fill(.fill.tertiary)
                Rectangle().fill(.tint.opacity(0.85)).frame(width: width * fraction)
                // 原始响度的位置
                Capsule().fill(.primary.opacity(0.18)).frame(width: 2, height: 16).offset(x: width / CGFloat(Self.range.upperBound) - 1)
                label.foregroundStyle(.primary)
                label.foregroundStyle(.white).mask(alignment: .leading) { Rectangle().frame(width: width * fraction) }
            }
            .clipShape(.rect(cornerRadius: 16))
            .contentShape(.rect)
            .gesture(DragGesture(minimumDistance: 4).onChanged { drag in
                let from = start ?? value
                start = from
                set(from + Float(drag.translation.width / width) * Self.range.upperBound)
            }.onEnded { _ in start = nil })
            .onTapGesture { point in withAnimation(Motion.snappy) { set(Float(point.x / width) * Self.range.upperBound) } }
        }
        .frame(height: 52)
        .haptic(.selection, trigger: value == 0 || value == 1 || value == Self.range.upperBound)
        .accessibilityElement()
        .accessibilityLabel(title)
        .accessibilityValue(Text(verbatim: SoundFormat.percent(value)))
        .accessibilityAdjustableAction { set(value + ($0 == .increment ? 0.1 : -0.1)) }
    }

    private var label: some View {
        HStack(spacing: 10) {
            Image(systemName: symbol).frame(width: 24)
            Text(title)
            Spacer()
            Text(verbatim: SoundFormat.percent(value)).monospacedDigit().contentTransition(.numericText(value: Double(value)))
        }
        .font(.subheadline.weight(.semibold))
        .padding(.horizontal, 14)
    }

    private func set(_ raw: Float) {
        let bounded = min(Self.range.upperBound, max(Self.range.lowerBound, raw))
        let next = abs(bounded - 1) <= 0.025 ? 1 : (bounded * 100).rounded() / 100
        if next != value { value = next }
    }
}
