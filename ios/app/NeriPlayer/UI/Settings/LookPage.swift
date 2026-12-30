import PhotosUI
import SwiftUI

/// 主题与背景：深浅色、主题色、背景图、播放页背景和应用图标
struct LookPage: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var settings = app.settings
        Form {
            Section {
                Picker("深浅色", selection: $settings.appearance) { ForEach(AppearanceChoice.allCases) { Text($0.title).tag($0) } }
                AccentPicker()
                CoverAccentToggle()
            }
            Section { WallpaperControls() } header: { Text("背景图片") } footer: { Text("铺在各个页面后面，播放页用的是封面的颜色，不受影响。") }
            Section {
                BackgroundTiles().padding(.vertical, 6).alignmentGuide(.listRowSeparatorLeading) { _ in 0 }
                switch settings.look.playerBackground {
                case .flowing: Toggle("跟着音乐起伏", isOn: $settings.look.followsMusic)
                case .blurred:
                    slider("模糊", value: $settings.look.coverBlur, in: LookSettings.coverBlurRange) { Text($0, format: .number.precision(.fractionLength(0))) }
                    slider("调暗", value: $settings.look.coverShade, in: LookSettings.coverShadeRange) { Text($0, format: .percent.precision(.fractionLength(0))) }
                case .plain: EmptyView()
                }
            } header: { Text("播放页背景") } footer: { Text("低电量模式和“减弱动态效果”打开时，流体会停下来。") }
            Section {
                Picker("文字大小", selection: $settings.look.textSize) { ForEach(TextSize.allCases) { Text($0.title).tag($0) } }
            } footer: { Text("只改这个应用里的文字，歌词字号在“歌词”里调。") }
            Section("应用图标") { AppIconPicker() }
        }
        .animation(Motion.gentle, value: app.wallpaper.image == nil)
        .animation(Motion.gentle, value: settings.look.playerBackground)
        .navigationTitle("主题与背景")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: settings.look.followsMusic) { app.sound.reload() }
        .onChange(of: settings.look.playerBackground) { app.sound.reload() }
    }
}

/// 选背景图，再调模糊和浓淡
struct WallpaperControls: View {
    @Environment(AppModel.self) private var app
    @State private var picked: PhotosPickerItem?
    @State private var isReading = false

    var body: some View {
        @Bindable var settings = app.settings
        let hasPicture = app.wallpaper.image != nil, isReading = isReading
        PhotosPicker(selection: $picked, matching: .images) {
            HStack {
                Label(hasPicture ? "换背景图" : "选背景图", systemImage: "photo")
                Spacer()
                if isReading { ProgressView() }
            }
            .contentShape(.rect)
        }
        .onChange(of: settings.look.wallpaperBlur) { _, value in app.wallpaper.render(blur: value) }
        .onChange(of: picked) { _, item in
            guard let item else { return }
            self.isReading = true
            Task {
                guard let isSet = await app.wallpaper.set(blur: { settings.look.wallpaperBlur }, reading: { try? await item.loadTransferable(type: Data.self) }) else { return }
                self.isReading = false
                picked = nil
                if !isSet { app.show("这张图片打不开，换一张试试", symbol: "photo.badge.exclamationmark") }
            }
        }
        if hasPicture {
            slider("模糊", value: $settings.look.wallpaperBlur, in: LookSettings.blurRange) { Text($0, format: .number.precision(.fractionLength(0))) }
            slider("浓淡", value: $settings.look.wallpaperOpacity, in: LookSettings.opacityRange) { Text($0, format: .percent.precision(.fractionLength(0))) }
            Button("清除背景", role: .destructive) {
                app.wallpaper.remove()
                (self.isReading, picked) = (false, nil)
            }
        }
    }
}

@MainActor
private func slider(_ title: LocalizedStringKey, value: Binding<Double>, in range: ClosedRange<Double>, @ViewBuilder label: (Double) -> Text) -> some View {
    VStack(spacing: 6) {
        LabeledContent(title) { label(value.wrappedValue).monospacedDigit() }
        Slider(value: value, in: range) { Text(title) }
    }
}

extension PlayerBackgroundStyle {
    var title: LocalizedStringKey {
        switch self {
        case .flowing: "流体"
        case .blurred: "模糊的封面"
        case .plain: "封面主色"
        }
    }
}

/// 一排色点，选中的那个带勾，最后一个是自己挑
struct AccentPicker: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        let selection = app.settings.accent, followsCover = app.settings.look.followsCover
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("主题色")
                Spacer()
                Text(followsCover ? "跟随封面" : selection.title).foregroundStyle(.secondary).contentTransition(.opacity)
            }
            HStack {
                ForEach(AccentChoice.presets) { choice in
                    Button { withAnimation(Motion.snappy) { pick(choice) } } label: {
                        Circle()
                            .fill(choice.color)
                            .frame(width: 30, height: 30)
                            .overlay {
                                Image(systemName: "checkmark").font(.footnote.weight(.bold)).foregroundStyle(choice.onColor).opacity(choice == selection ? 1 : 0).accessibilityHidden(true)
                            }
                            .contentShape(.circle.inset(by: -5))
                    }
                    .buttonStyle(.pressable)
                    .accessibilityLabel(choice.title)
                    .accessibilityAddTraits(choice == selection ? .isSelected : [])
                    Spacer(minLength: 0)
                }
                ColorPicker("自定义颜色", selection: custom, supportsOpacity: false)
                    .labelsHidden()
                    .overlay {
                        // 点击要落到下面的取色器上
                        if selection == .custom { Image(systemName: "checkmark").font(.caption2.weight(.black)).foregroundStyle(.white).shadow(radius: 2).allowsHitTesting(false).accessibilityHidden(true) }
                    }
            }
            // 跟随封面时选的颜色只是备用，淡一些，点一下就改用它
            .opacity(followsCover ? 0.45 : 1)
            if !followsCover, selection == .custom || !app.settings.look.savedAccents.isEmpty { SavedAccents().transition(.opacity) }
        }
        .padding(.vertical, 4)
        .animation(Motion.gentle, value: followsCover)
        .haptic(.selection, trigger: selection)
    }

    private func pick(_ choice: AccentChoice) {
        app.settings.accent = choice
        app.settings.look.followsCover = false
    }

    private var custom: Binding<Color> {
        .init(get: { Color(hex: app.settings.look.customAccent) }, set: { color in
            app.settings.look.customAccent = AccentShade.hex(UIColor(color))
            pick(.custom)
        })
    }
}

struct CoverAccentToggle: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var settings = app.settings
        Toggle(isOn: $settings.look.followsCover.animation(Motion.gentle)) {
            Text("跟随封面主题色")
            Text("跟着正在放的歌变，没有封面时用上面选的颜色")
        }
    }
}

/// 自己调出来的颜色可以存几个，换来换去不用重新找
private struct SavedAccents: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        let look = app.settings.look, isCustom = app.settings.accent == .custom
        ScrollView(.horizontal) {
            HStack(spacing: 12) {
                ForEach(look.savedAccents, id: \.self) { hex in
                    Button {
                        withAnimation(Motion.snappy) {
                            app.settings.look.customAccent = hex
                            app.settings.accent = .custom
                        }
                    } label: {
                        Circle().fill(Color(hex: hex)).frame(width: 26, height: 26)
                            .overlay { Circle().strokeBorder(.background, lineWidth: 2.5).padding(2).opacity(isCustom && look.customAccent == hex ? 1 : 0) }
                            .contentShape(.circle.inset(by: -6))
                    }
                    .buttonStyle(.pressable)
                    .contextMenu {
                        Button("删除该颜色", systemImage: "trash", role: .destructive) { withAnimation(Motion.gentle) { app.settings.look.savedAccents.removeAll { $0 == hex } } }
                    }
                    .accessibilityLabel("自定义颜色 \(String(format: "%06X", hex))")
                    .accessibilityAddTraits(isCustom && look.customAccent == hex ? .isSelected : [])
                }
                if isCustom, !look.savedAccents.contains(look.customAccent), look.savedAccents.count < LookSettings.savedAccentLimit {
                    Button("添加到取色盘", systemImage: "plus") { withAnimation(Motion.gentle) { app.settings.look.savedAccents.append(look.customAccent) } }
                        .font(.footnote)
                        .buttonStyle(.bordered)
                        .buttonBorderShape(.capsule)
                }
            }
            .padding(.vertical, 3)
        }
        .scrollIndicators(.hidden)
        .scrollClipDisabled()
    }
}

/// 和安卓端同一套图标
enum AppIconChoice: String, CaseIterable, Identifiable {
    case classic = "Classic", sakura = "Sakura", minimal = "Minimal", wave = "Wave", ribbon = "Ribbon", gold = "Gold", vinyl = "Vinyl", cassette = "Cassette", ink = "Ink"

    var id: Self { self }
    /// 默认图标在系统里没有名字
    var systemName: String? { self == .classic ? nil : "AppIcon\(rawValue)" }
    static var current: AppIconChoice { allCases.first { $0.systemName == UIApplication.shared.alternateIconName } ?? .classic }

    var title: LocalizedStringKey {
        switch self {
        // “经典”另外还是曲库里一类老歌的名字，译成别的语言是两个词
        case .classic: "经典图标"
        case .sakura: "樱"
        case .minimal: "极简"
        case .wave: "律动"
        case .ribbon: "丝结"
        case .gold: "黑金"
        case .vinyl: "黑胶"
        case .cassette: "磁带"
        case .ink: "远山"
        }
    }
}

struct AppIconPicker: View {
    @Environment(AppModel.self) private var app
    @State private var current = AppIconChoice.current

    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 76), spacing: 12)], spacing: 16) {
            ForEach(AppIconChoice.allCases) { choice in
                let isOn = choice == current
                Button { change(choice) } label: {
                    VStack(spacing: 7) {
                        Image("Icon\(choice.rawValue)")
                            .resizable()
                            .frame(width: 60, height: 60)
                            .clipShape(.rect(cornerRadius: 14, style: .continuous))
                            .overlay { RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(.primary.opacity(0.1), lineWidth: 0.5) }
                            .padding(4)
                            .overlay { RoundedRectangle(cornerRadius: 18, style: .continuous).strokeBorder(.tint, lineWidth: 2.5).opacity(isOn ? 1 : 0) }
                        Text(choice.title).font(.caption.weight(isOn ? .semibold : .regular)).foregroundStyle(isOn ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
                    }
                    .contentShape(.rect)
                }
                .buttonStyle(.pressable(0.94))
                .accessibilityAddTraits(isOn ? .isSelected : [])
            }
        }
        .padding(.vertical, 6)
        .animation(Motion.snappy, value: current)
        .haptic(.selection, trigger: current)
    }

    private func change(_ choice: AppIconChoice) {
        guard choice != current else { return }
        Task {
            do {
                try await UIApplication.shared.setAlternateIconName(choice.systemName)
                current = choice
            } catch { app.show("系统没有换成这个图标，请稍后再试", symbol: "exclamationmark.triangle") }
        }
    }
}

/// 首页放哪些内容、谁在前面
struct HomeLayoutPage: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        let layout = app.settings.home
        let shown = layout.blocks(isInternational: app.settings.content.isInternational, added: app.mods.homeBlocks), isReplaced = app.mods.homeTurn?.owner?.page != nil
        List {
            ModHomeSection()
            Section {
                ForEach(shown) { block in
                    Toggle(isOn: .init(get: { !layout.hidden.contains(block.id) }, set: { isOn in
                        if isOn { app.settings.home.hidden.remove(block.id) } else { app.settings.home.hidden.insert(block.id) }
                    })) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(block.title)
                            if case .shelf(let id) = block, !id.isAvailable(app.accounts) {
                                Text(id == .serverRecent || id == .serverRandom ? "添加音乐服务器后显示" : "登录网易云音乐后显示").font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                }
                .onMove { from, to in
                    var blocks = shown
                    blocks.move(fromOffsets: from, toOffset: to)
                    app.settings.home.arrange(blocks)
                }
            } footer: { Text("拖动右边的横线调整先后。没有内容的栏目会自动收起来。") }
                .disabled(isReplaced)
            Button("恢复默认") { withAnimation(Motion.gentle) { app.settings.home = HomeLayout() } }.disabled(isReplaced || layout == HomeLayout())
        }
        .environment(\.editMode, .constant(.active))
        .navigationTitle("首页内容")
        .navigationBarTitleDisplayMode(.inline)
    }
}
