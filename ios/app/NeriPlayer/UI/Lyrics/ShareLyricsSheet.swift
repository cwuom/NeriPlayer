import NeriCore
import Photos
import PhotosUI
import SwiftUI

/// 先选要分享的几句，再复制、发文字，或者做成图片
struct ShareLyricsSheet: View {
    let song: Song
    let firstLine: Int?
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var selection: Set<Int> = []
    /// 打开时就留一份：选到一半换了歌，歌词不能变成下一首的
    @State private var rows: [LyricRow] = []
    /// 有逐字时间才有，内容是整首歌的逐字 LRC
    @State private var lrc: String?
    @State private var exported: URL?

    var body: some View {
        @Bindable var settings = app.settings
        NavigationStack {
            ScrollViewReader { scroller in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 0) {
                        ForEach(rows) { row in lineButton(row).id(row.id) }
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                }
                .task {
                    guard rows.isEmpty, app.player.song?.key == song.key else { return }
                    rows = app.lyrics.rows.filter { !$0.isInterlude }
                    lrc = app.lyrics.state.value.flatMap { app.core.lyrics.lrcFile(lyrics: $0, offsetMs: app.lyrics.offsetMs) }
                    let first = firstLine ?? app.lyrics.row(at: app.lyrics.positionMs)
                    guard let first, rows.contains(where: { $0.id == first }) else { return }
                    selection = [first]
                    // 等这几百行排出来才滚得过去
                    await Task.yield()
                    scroller.scrollTo(first, anchor: .center)
                }
            }
            .navigationTitle(selection.isEmpty ? "选几句歌词" : "已选 \(selection.count) 句")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                if let lrc { ToolbarItem(placement: .primaryAction) { Button("导出为 LRC", systemImage: "square.and.arrow.down") { export(lrc) } } }
                if rows.contains(where: { $0.translation != nil }) {
                    ToolbarItem(placement: .primaryAction) { Toggle("带翻译", systemImage: "character.bubble", isOn: $settings.lyricCard.showsTranslation) }
                }
            }
            .fileMover(isPresented: .init(get: { exported != nil }, set: { if !$0 { exported = nil } }), file: exported) { result in
                switch result {
                case .success: app.show("LRC 导出成功")
                case .failure: app.show("LRC 导出失败", symbol: "exclamationmark.triangle")
                }
            }
            .safeAreaInset(edge: .bottom) { actions }
            .haptic(.selection, trigger: selection)
        }
    }

    private func lineButton(_ row: LyricRow) -> some View {
        let isOn = selection.contains(row.id)
        return Button { toggle(row.id) } label: {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(verbatim: row.text).font(.body.weight(.semibold))
                    if app.settings.lyricCard.showsTranslation, let translation = row.translation { Text(verbatim: translation).font(.subheadline).foregroundStyle(.secondary) }
                }
                Spacer(minLength: 0)
                Image(systemName: isOn ? "checkmark.circle.fill" : "circle").foregroundStyle(isOn ? AnyShapeStyle(.tint) : AnyShapeStyle(.quaternary)).contentTransition(.symbolEffect(.replace))
            }
            .multilineTextAlignment(.leading)
            .padding(.horizontal, 14)
            .padding(.vertical, 11)
            .background(.tint.opacity(isOn ? 0.12 : 0), in: .rect(cornerRadius: 14))
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isOn ? .isSelected : [])
        .contextMenu {
            Button("从上一处选到这里", systemImage: "arrow.up.and.down.text.horizontal") { extend(to: row.id) }.disabled(selection.isEmpty)
        }
    }

    private func toggle(_ id: Int) {
        withAnimation(Motion.snappy) { if selection.contains(id) { selection.remove(id) } else { selection.insert(id) } }
    }

    private func extend(to id: Int) {
        guard let near = selection.min(by: { abs($0 - id) < abs($1 - id) }) else { return }
        let range = min(near, id)...max(near, id)
        withAnimation(Motion.snappy) { selection.formUnion(rows.map(\.id).filter(range.contains)) }
    }

    private func export(_ lrc: String) {
        let folder = URL.temporaryDirectory.appending(path: "lrc", directoryHint: .isDirectory), file = folder.appending(path: song.lrcFileName)
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try Data(lrc.utf8).write(to: file, options: .atomic)
            exported = file
        } catch { app.show("LRC 导出失败", symbol: "exclamationmark.triangle") }
    }

    private var chosen: [LyricRow] { rows.filter { selection.contains($0.id) } }

    private var text: String { chosen.lyricText(withTranslation: app.settings.lyricCard.showsTranslation) }

    private var actions: some View {
        // 字很大时三个按钮一行放不下
        let row = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: 10)) : AnyLayout(HStackLayout(spacing: 12))
        return row {
            Button("复制", systemImage: "doc.on.doc") { copyText(text, app: app); dismiss() }
            ShareLink("发文字", item: text.lyricQuote(from: song))
            NavigationLink {
                LyricCardDesigner(content: chosen.lyricCard(for: song), song: song)
            } label: { Label("做成图片", systemImage: "photo").frame(maxWidth: .infinity) }
            .buttonStyle(.borderedProminent)
        }
        .buttonStyle(.bordered)
        .buttonBorderShape(.capsule)
        .controlSize(.large)
        .font(.subheadline.weight(.semibold))
        .labelStyle(.titleOnly)
        .lineLimit(1)
        .disabled(selection.isEmpty)
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(.bar)
    }
}

extension Song {
    /// 本机的歌和音频文件同名，放在一起时别的播放器才认得
    var lrcFileName: String {
        let name = relativePath.map { URL(filePath: $0).deletingPathExtension().lastPathComponent }.flatMap { $0.isEmpty ? nil : $0 } ?? title
        let safe = name.replacing(/[\\\/:*?"<>|\p{Cc}]/, with: "-").trimmingCharacters(in: CharacterSet(charactersIn: " .-"))
        return "\(safe.isEmpty ? "lyrics" : safe).lrc"
    }
}

/// 选版式、比例和颜色，上面实时看效果
struct LyricCardDesigner: View {
    let content: LyricCardContent
    let song: Song
    @Environment(AppModel.self) private var app
    @State private var cover: UIImage?
    @State private var seed: CardColor?
    @State private var picked: PhotosPickerItem?
    @State private var loading: Task<Void, Never>?
    /// 新选的图还没换上，这时导出的会是旧的
    @State private var isChanging = false
    @State private var isSaving = false
    @Environment(\.onAccent) private var onAccent
    @State private var preview: LyricCardRenderer.Output?
    @State private var shared: SharedCard?

    private struct SharedCard: Identifiable { let id = UUID(); let url: URL; let note: String? }
    private struct RenderKey: Equatable { var style: LyricCardStyle; var cover: ObjectIdentifier?; var isReady: Bool }

    private static let colors: [UInt32] = [0x1D1C21, 0xF7F3EA, 0xC8553D, 0xE0A458, 0x4F7C62, 0x3D6B8C, 0x5B4B8A, 0xB5657B]

    var body: some View {
        @Bindable var settings = app.settings
        VStack(spacing: 0) {
            ZStack {
                if let preview {
                    Image(uiImage: preview.image).resizable().aspectRatio(contentMode: .fit).clipShape(.rect(cornerRadius: 14)).shadow(color: .black.opacity(0.18), radius: 18, y: 8)
                        .accessibilityLabel("图片预览")
                } else {
                    ProgressView()
                }
                if isChanging, preview != nil { ProgressView().controlSize(.large).padding(18).background(.regularMaterial, in: .circle) }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .padding(.horizontal, 28)
            .padding(.vertical, 18)
            if preview?.isGrown == true { Text("歌词比较多，图片自动加长了").font(.footnote).foregroundStyle(.secondary).padding(.bottom, 8) }
            options($settings.lyricCard)
        }
        .navigationTitle("制作图片")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                Button("存到相册", systemImage: "square.and.arrow.down", action: save).disabled(seed == nil || isChanging || isSaving)
                Button("分享", systemImage: "square.and.arrow.up", action: share).disabled(seed == nil || isChanging)
            }
        }
        .sheet(item: $shared) { ActivityView(url: $0.url, note: $0.note).presentationDetents([.medium, .large]) }
        .task { if seed == nil, loading == nil { load(nil) } }
        .task(id: RenderKey(style: app.settings.lyricCard, cover: cover.map(ObjectIdentifier.init), isReady: seed != nil)) {
            guard let seed else { return }
            let output = await LyricCardRenderer(content: content, style: app.settings.lyricCard, cover: cover, seed: seed).render(pixels: 810)
            guard !Task.isCancelled else { return }
            withAnimation(Motion.gentle) { preview = output }
        }
        .onChange(of: picked) { _, item in load(item) }
        .onDisappear {
            loading?.cancel()
            loading = nil
            isChanging = false
        }
    }

    /// 空的是用歌曲封面。云端的照片要下载一会儿，这时又选了别的，先选的那张不能再盖上来
    private func load(_ item: PhotosPickerItem?) {
        loading?.cancel()
        isChanging = true
        loading = Task {
            defer { if !Task.isCancelled { isChanging = false } }
            var image: UIImage?
            if let item {
                if let data = try? await item.loadTransferable(type: Data.self) { image = await ImagePipeline.decode(data, pixels: 1440) }
                guard !Task.isCancelled else { return }
                if image == nil {
                    // 歌曲封面还没取到就换了图的，回去接着取，不然一直没有图可看
                    if seed == nil { picked = nil }
                    return app.show("这张图片打不开，请换一张", symbol: "photo")
                }
            } else {
                image = await song.coverUrl.asyncImage()
            }
            let color = if let image { await CardColor(UIColor(Palette.extract(from: image).accent)) } else { CardColor(hex: 0x4A5C8A) }
            guard !Task.isCancelled else { return }
            (cover, seed) = (image, color)
        }
    }

    private func options(_ style: Binding<LyricCardStyle>) -> some View {
        ScrollView {
            VStack(spacing: 18) {
                strip(LyricCardStyle.Theme.allCases, title: \.title, isOn: { $0 == style.wrappedValue.theme }) { style.wrappedValue.apply($0) }
                Picker("比例", selection: style.ratio) { ForEach(LyricCardStyle.Ratio.allCases) { Text($0.title).tag($0) } }.pickerStyle(.segmented).padding(.horizontal, 20)
                palette(style)
                VStack(spacing: 14) {
                    HStack(spacing: 12) {
                        Picker("字体", selection: .init(get: { style.wrappedValue.isSerif }, set: { style.wrappedValue.serif = $0 })) {
                            Text("黑体").tag(false)
                            Text("宋体").tag(true)
                        }
                        Picker("对齐", selection: .init(get: { style.wrappedValue.isCentered }, set: { style.wrappedValue.centered = $0 })) {
                            Text("靠左").tag(false)
                            Text("居中").tag(true)
                        }
                    }
                    .pickerStyle(.segmented)
                    Grid(alignment: .leading, horizontalSpacing: 14, verticalSpacing: 14) {
                        slider("歌词字号", style.textScale, in: 0.6...1.5)
                        if style.wrappedValue.theme == .cover { slider("背景模糊", style.blur, in: 0...1) }
                    }
                    if content.lines.contains(where: { $0.translation != nil }) { Toggle("带翻译", isOn: style.showsTranslation) }
                    Toggle("歌名和歌手", isOn: style.showsSong)
                    Toggle("NeriPlayer 标识", isOn: style.showsBrand)
                    HStack {
                        PhotosPicker(selection: $picked, matching: .images) { Label("换成相册里的图片", systemImage: "photo") }
                        Spacer()
                        if picked != nil {
                            Button("用回封面") { picked = nil }
                        }
                    }
                    .buttonStyle(.borderless)
                }
                .padding(.horizontal, 20)
            }
            .padding(.vertical, 18)
        }
        .frame(maxHeight: 330)
        .background(.bar)
    }

    private func strip<Item: Identifiable>(_ items: [Item], title: KeyPath<Item, LocalizedStringResource>, isOn: @escaping (Item) -> Bool, pick: @escaping (Item) -> Void) -> some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                ForEach(items) { item in
                    Button { pick(item) } label: {
                        Text(item[keyPath: title]).font(.subheadline.weight(.medium)).padding(.horizontal, 16).padding(.vertical, 8)
                            .foregroundStyle(isOn(item) ? AnyShapeStyle(onAccent) : AnyShapeStyle(.primary))
                            .background(isOn(item) ? AnyShapeStyle(.tint) : AnyShapeStyle(.fill.tertiary), in: .capsule)
                    }
                    .buttonStyle(.pressable)
                    .accessibilityAddTraits(isOn(item) ? .isSelected : [])
                }
            }
            .padding(.horizontal, 20)
        }
        .scrollIndicators(.hidden)
        .haptic(.selection, trigger: app.settings.lyricCard.theme)
    }

    private func palette(_ style: Binding<LyricCardStyle>) -> some View {
        ScrollView(.horizontal) {
            HStack(spacing: 12) {
                swatch(nil, style)
                ForEach(Self.colors, id: \.self) { swatch($0, style) }
                ColorPicker("自定义颜色", selection: .init(
                    get: { Color(uiColor: CardColor(hex: style.wrappedValue.color ?? 0xFFFFFF).ui()) },
                    set: { value in
                        let color = CardColor(UIColor(value))
                        style.wrappedValue.color = UInt32(color.red * 255) << 16 | UInt32(color.green * 255) << 8 | UInt32(color.blue * 255)
                    }
                ), supportsOpacity: false).labelsHidden()
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 3)
        }
        .scrollIndicators(.hidden)
    }

    private func swatch(_ hex: UInt32?, _ style: Binding<LyricCardStyle>) -> some View {
        let isOn = style.wrappedValue.color == hex
        return Button { style.wrappedValue.color = hex } label: {
            ZStack {
                if let hex { Circle().fill(Color(uiColor: CardColor(hex: hex).ui())) } else {
                    Circle().fill(Color(uiColor: (seed ?? .dark).ui()))
                    Image(systemName: "eyedropper").font(.caption.weight(.semibold)).foregroundStyle(.white)
                }
            }
            .frame(width: 30, height: 30)
            .overlay { Circle().strokeBorder(.primary.opacity(0.15)) }
            .padding(3)
            .overlay { Circle().strokeBorder(.tint, lineWidth: isOn ? 2 : 0) }
        }
        .buttonStyle(.pressable)
        .accessibilityLabel(hex == nil ? "从图片取色" : "颜色 \(String(hex ?? 0, radix: 16, uppercase: true))")
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }

    private func slider(_ title: LocalizedStringKey, _ value: Binding<Double>, in range: ClosedRange<Double>) -> some View {
        GridRow {
            Text(title).fixedSize()
            Slider(value: value, in: range, step: 0.05) { Text(title) }
            Text(value.wrappedValue.formatted(.percent.precision(.fractionLength(0)))).font(.subheadline.monospacedDigit()).foregroundStyle(.secondary).fixedSize().frame(minWidth: 48, alignment: .trailing)
        }
    }

    private func finished() async -> Data? {
        guard let seed else { return nil }
        return await LyricCardRenderer(content: content, style: app.settings.lyricCard, cover: cover, seed: seed).render(pixels: 1440).image.pngData()
    }

    private func save() {
        isSaving = true
        Task {
            defer { isSaving = false }
            guard let data = await finished() else { return }
            do {
                try await PHPhotoLibrary.shared().performChanges { @Sendable in PHAssetCreationRequest.forAsset().addResource(with: .photo, data: data, options: nil) }
                app.show("已存到相册", symbol: "photo")
            } catch {
                app.show("没有存到相册的权限，可以在系统设置里打开", symbol: "photo")
            }
        }
    }

    private func share() {
        app.perform {
            guard let data = await finished() else { return }
            let url = URL.temporaryDirectory.appending(path: "NeriPlayer.png")
            try data.write(to: url, options: .atomic)
            shared = SharedCard(url: url, note: await app.mods.note(for: song))
        }
    }
}

private extension String? {
    @MainActor
    func asyncImage() async -> UIImage? {
        guard let self else { return nil }
        return await ImagePipeline.shared.image(self, pixels: 1080)
    }
}

/// 系统的分享面板
struct ActivityView: UIViewControllerRepresentable {
    let url: URL
    var note: String?
    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: [url as Any] + (note.map { [$0] } ?? []), applicationActivities: nil)
    }
    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}
