import SwiftUI

/// 设置里的空间音频：开关、由谁渲染，和每个人自己的调整。改了正在放的歌立刻跟着变
struct SpatialPage: View {
    @Environment(AppModel.self) private var app
    @State private var bytes: Int64 = 0

    var body: some View {
        @Bindable var spatial = app.spatial
        let isOn = app.settings.preparing.spreadsSound
        Form {
            Section {
                SpatialSwitch()
            } footer: {
                VStack(alignment: .leading, spacing: 6) {
                    Text("人声在前，乐器在四周。没预处理的歌边放边算。")
                    Text("开着变调、卡拉 OK 或模组音效时不生效。")
                }
            }
            if isOn {
                if app.settings.preparing.rendersInApp {
                    Section {
                        NavigationLink { HeadFitPage().pageBackdrop() } label: {
                            VStack(alignment: .leading, spacing: 3) {
                                Text("方位校准")
                                Text("按你的头，调整两侧声音的位置").font(.footnote).foregroundStyle(.secondary)
                            }
                        }
                    }
                }
                placement($spatial.taste)
                parts($spatial.taste)
                tone($spatial.taste)
                Section {
                    LabeledContent("占用空间", value: bytes.formatted(.byteCount(style: .file, spellsOutZero: false)))
                    Button("恢复默认") { withAnimation(Motion.gentle) { spatial.taste = SpatialTaste() } }
                        .disabled(!spatial.taste.isChanged)
                }
            }
        }
        .animation(Motion.gentle, value: [isOn, app.settings.preparing.rendersInApp])
        .navigationTitle("空间音频")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: app.preparer.progress.finished) {
            let store = app.spatial.store
            bytes = await Task.detached(priority: .utility) { store.usedBytes }.value
        }
    }

    private func placement(_ taste: Binding<SpatialTaste>) -> some View {
        Section {
            Picker("摆位", selection: taste.way.animation(Motion.gentle)) { ForEach(SpatialTaste.Way.allCases) { Text($0.title).tag($0) } }
                .pickerStyle(.segmented)
                .labelsHidden()
            PlacementStage(taste: taste, isWhole: app.spatial.parts == .plain, isEnabled: app.spatial.parts == .ready)
        } header: { Text("摆位") } footer: {
            VStack(alignment: .leading, spacing: 6) {
                Text(taste.wrappedValue.way.note)
                if let name = app.spatial.headphonesName { Text("只用于 \(name)") }
            }
        }
    }

    /// 单独调人声和每种乐器的，歌拆开了才有用
    private func parts(_ taste: Binding<SpatialTaste>) -> some View {
        let state = app.spatial.parts
        return Section {
            if let reason = state.reason {
                HStack {
                    Label(reason, systemImage: "info.circle").foregroundStyle(.secondary)
                    if state == .failed {
                        Spacer()
                        Button("重试") { app.spatial.installer.install() }.buttonStyle(.borderless)
                    }
                }
                .font(.footnote)
            }
            Group {
                level("人声 / 伴奏", taste.voice, note: "往右人声多，往左伴奏多")
                level("鼓", taste.drums, note: "鼓和镲有多响")
                level("贝斯", taste.bass, note: "贝斯有多响")
                level("其他乐器", taste.others, note: "吉他、钢琴、弦乐这些有多响")
                SoundSlider(title: "人声居中", note: "越小越接近原曲的位置", value: taste.centre, standard: 1)
                SoundSlider(title: "包围感", note: "越大，乐器越往身后去", value: taste.behind, range: SpatialTaste.depths, standard: 1)
                SoundSlider(title: "鼓靠后", note: "把鼓从前面挪到身后", value: taste.drumsBehind)
                SoundSlider(title: "左右散开", note: "把挤在中间的声音往两边推开", value: taste.open, range: SpatialTaste.depths, standard: 1)
            }
            .disabled(state != .ready)
        }
        .animation(Motion.gentle, value: state)
    }

    private func tone(_ taste: Binding<SpatialTaste>) -> some View {
        Section {
            Toggle(isOn: taste.calibrates) {
                VStack(alignment: .leading, spacing: 3) {
                    Text("按歌校准")
                    Text("自动平衡人声和伴奏，调匀高低音").font(.footnote).foregroundStyle(.secondary)
                }
            }
            level("低音", taste.low, note: "整首歌最沉的那部分")
            level("高音", taste.high, note: "整首歌有多亮，太多会刺耳")
            level("左右平衡", taste.balance, note: "左右听着不一样响时用")
            SoundSlider(title: "音色校正", note: "抵消耳机改掉的音色，觉得闷就调小", value: taste.tone, standard: 1)
            if app.settings.preparing.rendersInApp {
                SoundSlider(title: "房间感", note: "像在屋子里听，太多会显得远", value: taste.room, range: SpatialTaste.depths, standard: 1)
                SoundSlider(title: "头部大小", note: "两侧的声音放到多靠外，正好贴着耳边最自然", value: taste.head, range: SpatialTaste.heads, step: 0.01, standard: 1)
            }
        } header: { Text("音色") }
    }

    private func level(_ title: LocalizedStringResource, _ value: Binding<Float>, note: LocalizedStringResource) -> some View {
        SoundSlider(title: title, note: note, value: value, range: SpatialTaste.strengths, step: 0.5, format: SoundFormat.decibels)
    }
}

/// 空间音频的开关，单独一页和音效里都有。拨动后正在放的歌立刻跟着变
struct SpatialSwitch: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var settings = app.settings
        Toggle("空间音频（实验）", isOn: $settings.preparing.spreadsSound)
            .onChange(of: settings.preparing.spreadsSound) { app.spatial.switched() }
        if settings.preparing.spreadsSound {
            Toggle(isOn: $settings.preparing.rendersInApp) {
                VStack(alignment: .leading, spacing: 3) {
                    Text("由应用渲染")
                    Text("给没有空间音频的耳机用，别和耳机自带的同时开").font(.footnote).foregroundStyle(.secondary)
                }
            }
            .onChange(of: settings.preparing.rendersInApp) { app.spatial.apply() }
            if app.spatial.needsAnswer {
                @Bindable var spatial = app.spatial
                Toggle(isOn: $spatial.isHeadphones) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("现在连的是耳机")
                        Text("蓝牙音箱和车载音响不适合用，请不要打开。").font(.footnote).foregroundStyle(.secondary)
                    }
                }
            }
            note
        }
    }

    @ViewBuilder private var note: some View {
        let isInApp = app.settings.preparing.rendersInApp, isSystemOn = app.spatial.isSystemOn
        if !app.spatial.isPlayable {
            if !app.spatial.needsAnswer { Label("连接耳机后生效", systemImage: "headphones").font(.footnote).foregroundStyle(.secondary) }
        } else if isInApp, isSystemOn {
            Label("系统的空间音频还开着，请在控制中心关闭", systemImage: "exclamationmark.triangle").font(.footnote).foregroundStyle(.orange)
        } else if !isInApp, !isSystemOn {
            Label("请在控制中心打开空间音频。耳机不支持时，可以由应用渲染", systemImage: "info.circle").font(.footnote).foregroundStyle(.secondary)
        } else if app.sound.remixesChannels {
            Label("与单声道、左右互换、消除人声冲突，已暂停", systemImage: "info.circle").font(.footnote).foregroundStyle(.secondary)
        }
    }
}

private extension SpatialModel.Parts {
    /// 为什么不能调
    var reason: LocalizedStringKey? {
        switch self {
        case .ready: nil
        case .silent: "播放歌曲后可以调"
        case .inactive: "空间音频生效后可以调"
        case .waiting: "缓冲完就开始算"
        case .computing: "正在算这首歌…"
        case .plain: "这首歌原样铺开，没有拆分"
        case .impossible: "这首歌不能拆分"
        case .downloading: "正在下载模型…"
        case .failed: "模型没下载成功"
        }
    }
}

private extension SpatialTaste.Way {
    var title: LocalizedStringKey {
        switch self {
        case .auto: "自动"
        case .placed: "六轨"
        case .plain: "原样铺开"
        }
    }

    var note: LocalizedStringKey {
        switch self {
        case .auto: "默认六轨，原曲已经很宽的歌原样铺开"
        case .placed: "人声、鼓、贝斯和其他乐器各有位置"
        case .plain: "不拆乐器，把左右声道铺到前方"
        }
    }
}
