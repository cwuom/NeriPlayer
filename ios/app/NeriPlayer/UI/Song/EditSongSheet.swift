import NeriCore
import PhotosUI
import SwiftUI

/// 改歌名、歌手和封面。平台上的歌不会动；这台设备上有文件的，可以选择一起写进文件
struct EditSongSheet: View {
    let song: Song
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @ScaledMetric(relativeTo: .body) private var labelWidth = 62.0
    @State private var original: Song?
    @State private var title = ""
    @State private var artist = ""
    @State private var cover: String?
    /// 换过几次封面。照片要从 iCloud 取的时候可能很慢，这中间又换过的话，迟到的那张不算
    @State private var coverTurn = 0
    @State private var isFetchingCover = false
    /// 打开时或者上次存好时的样子，没动过的那几样不写，别的设备可能刚改过
    @State private var opened: (title: String, artist: String, cover: String?)?
    /// 已经换上但没能写进文件的封面，再点保存时接着写
    @State private var unwritten: String?
    @State private var picked: PhotosPickerItem?
    @State private var isAskingLink = false
    @State private var link = ""
    @State private var isMatching = false
    @State private var hasFile = false
    /// 打开时那份文件，保存时位置上换成了别的就不写
    @State private var stamp: String?
    @State private var asksWhere = false
    @State private var isSaving = false
    @State private var failure: LocalizedStringResource?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    VStack(spacing: 16) {
                        CoverImage(reference: cover, size: 168, cornerRadius: 16)
                            .shadow(color: .black.opacity(0.16), radius: 14, y: 8)
                            .animation(Motion.gentle, value: cover)
                            .overlay { if isFetchingCover { ProgressView().controlSize(.large).padding(18).background(.regularMaterial, in: .circle) } }
                        coverMenu
                    }
                    .frame(maxWidth: .infinity)
                    .listRowBackground(Color.clear)
                }
                Section {
                    field("歌名", text: $title, original: original?.title)
                    field("歌手名", text: $artist, original: original?.artist)
                } footer: {
                    if !hasFile {
                        Text("只改你自己看到的样子，平台上的歌不会动。开了同步的话，其他设备也会跟着改。")
                    } else {
                        Text("平台上的歌不会动。保存时可以选要不要一起写进这台设备上的文件。")
                    }
                }
                if let failure {
                    Section {
                        Button("重试", systemImage: "arrow.clockwise") { Task { await load() } }
                    } header: { Text("原来的信息没有载入，暂时不能保存") } footer: { Text(failure) }
                }
                Section {
                    Button("按歌名自动补全", systemImage: "text.magnifyingglass") { isMatching = true }
                    if let keptCover, cover != keptCover {
                        Button("换回文件原来的封面", systemImage: "photo.badge.arrow.down") { change(to: keptCover) }
                    }
                    if hasChanges {
                        Button("恢复原样", systemImage: "arrow.uturn.backward", role: .destructive, action: restore).labelStyle(.destructive)
                    }
                }
            }
            // 存完就关了，这时再改的会丢掉
            .disabled(isSaving)
            .navigationTitle("编辑歌曲信息")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if isSaving {
                        ProgressView()
                    } else {
                        Button("保存") { if hasFile, isDirty { asksWhere = true } else { save(toFile: false) } }
                            .disabled(original == nil || title.trimmed.isEmpty || isFetchingCover)
                            .confirmationDialog("要一起写进文件吗？", isPresented: $asksWhere, titleVisibility: .visible) {
                                Button("写进文件") { save(toFile: true) }
                                Button("只在应用里改") { save(toFile: false) }
                            } message: { Text("写进文件后，拷到别处也是改过的样子。") }
                    }
                }
            }
            .navigationDestination(isPresented: $isMatching) {
                SongMatchPage(keyword: [title, artist].map(\.trimmed).filter { !$0.isEmpty }.joined(separator: " ")) { found in
                    title = found.title
                    artist = found.artist
                    if let reference = found.coverUrl { change(to: reference) }
                    isMatching = false
                }
            }
        }
        .task { await load() }
        .onChange(of: picked) { _, item in
            guard let item else { return }
            coverTurn += 1
            isFetchingCover = true
            let turn = coverTurn
            app.perform {
                defer { if turn == coverTurn { isFetchingCover = false } }
                guard let data = try await item.loadTransferable(type: Data.self), let reference = await LocalLibrary.storeCover(data) else { return }
                if turn == coverTurn { change(to: reference) }
            }
        }
        .alert("图片链接", isPresented: $isAskingLink) {
            TextField("https://", text: $link).textInputAutocapitalization(.never).autocorrectionDisabled().keyboardType(.URL)
            Button("取消", role: .cancel) {}
            Button("使用") {
                guard let url = URL(string: link.trimmed), url.scheme?.hasPrefix("http") == true else {
                    return app.show("这个链接打不开，要以 https:// 开头", symbol: "exclamationmark.triangle")
                }
                change(to: url.absoluteString)
            }
        }
        .interactiveDismissDisabled(isDirty)
    }

    private func change(to reference: String?) {
        coverTurn += 1
        isFetchingCover = false
        cover = reference
    }

    private var coverMenu: some View {
        ButtonRow {
            PhotosPicker(selection: $picked, matching: .images) { Label("选照片", systemImage: "photo") }
            Button("用链接", systemImage: "link") {
                link = cover.flatMap { $0.hasPrefix("http") ? $0 : nil } ?? ""
                isAskingLink = true
            }
        }
        .font(.subheadline.weight(.medium))
        .buttonStyle(.bordered)
        .buttonBorderShape(.capsule)
    }

    /// 批量换封面之前留下的那张
    private var keptCover: String? {
        let reference = LocalLibrary.coverScheme + LocalLibrary.originalCover(of: song.key) + ".jpg"
        return LocalLibrary.coverURL(reference).flatMap { FileManager.default.fileExists(atPath: $0.path) ? reference : nil }
    }

    private func field(_ name: LocalizedStringKey, text: Binding<String>, original: String?) -> some View {
        HStack {
            Text(name).foregroundStyle(.secondary).frame(width: labelWidth, alignment: .leading)
            TextField(name, text: text, axis: .vertical).lineLimit(1...3)
            if let original, original != text.wrappedValue {
                Button("还原", systemImage: "arrow.uturn.backward") { text.wrappedValue = original }
                    .labelStyle(.iconOnly).buttonStyle(.borderless).foregroundStyle(.secondary)
            }
        }
    }

    private var hasChanges: Bool {
        guard let original else { return false }
        return title != original.title || artist != original.artist || cover != original.coverUrl
    }

    private var isDirty: Bool { opened.map { title != $0.title || artist != $0.artist || cover != $0.cover } ?? false || unwritten != nil }

    /// 有的列表给的是平台上的样子，之前改过的要先套上，不然只改歌手会把改过的歌名退回去
    private var shown: Song { app.core.asSaved(songs: [song]).first ?? song }

    private func load() async {
        // 重试时已经改过的字要留着
        if failure == nil {
            stamp = await writer.stamp(of: song)
            let shown = shown
            (title, artist, cover) = (shown.title, shown.artist, shown.coverUrl)
            opened = (title, artist, cover)
        }
        do {
            original = try await app.core.details.original(song: song)
            failure = nil
        } catch { failure = error.kind.text }
        hasFile = await writer.target(of: song) != nil
    }

    private var writer: SongFileWriter { SongFileWriter(app) }

    private func restore() {
        guard let original else { return }
        withAnimation(Motion.gentle) {
            (title, artist) = (original.title, original.artist)
            change(to: original.coverUrl)
        }
    }

    private func save(toFile: Bool) {
        guard let original, let opened, !isSaving else { return }
        let name = title.trimmed, singer = artist.trimmed, picture = cover
        let newCover = picture == opened.cover && picture != unwritten ? nil : picture
        // 上次只差封面，歌名和歌手已经写过了。文件里的这期间可能又改过，没再动的不能拿旧的盖回去
        let isRetry = unwritten != nil
        var kept: Set<SongLabel> = []
        if name == opened.title { kept.insert(.title) }
        if singer == opened.artist { kept.insert(.artist) }
        if picture == opened.cover { kept.insert(.cover) }
        isSaving = true
        app.perform {
            defer { isSaving = false }
            _ = try await app.core.details.save(
                song: song, title: name == original.title ? nil : name, artist: singer == original.artist ? nil : singer, coverUrl: picture == original.coverUrl ? nil : picture, kept: kept
            )
            guard toFile else {
                app.show("已保存")
                return dismiss()
            }
            switch try? await writer.write(
                title: isRetry && name == opened.title ? nil : name, artist: isRetry && singer == opened.artist ? nil : singer, cover: newCover, of: song, since: stamp
            ) {
            case .whole: app.show("已保存，也写进了文件")
            case .withoutCover:
                // 页面留着，联上网再点一次保存就能接着写
                (self.opened, unwritten) = ((name, singer, picture), picture)
                stamp = await writer.stamp(of: song)
                return app.show("已保存，但封面没取到，文件里还是原来那张", symbol: "exclamationmark.triangle")
            default: app.show("已保存。这个文件写不进去，只在应用里改了")
            }
            dismiss()
        }
    }
}

/// 从平台搜到的歌里挑一首，拿它的歌名、歌手和封面
private struct SongMatchPage: View {
    @State private var keyword: String
    let pick: (Song) -> Void
    @Environment(AppModel.self) private var app
    @State private var state = Loadable<[Song]>.loading
    @State private var attempt = 0

    init(keyword: String, pick: @escaping (Song) -> Void) {
        _keyword = State(initialValue: keyword)
        self.pick = pick
    }

    var body: some View {
        List {
            switch state {
            case .loading: ProgressView().frame(maxWidth: .infinity).listRowBackground(Color.clear)
            case .failed(let kind): FailureView(kind: kind) { attempt += 1 }.listRowBackground(Color.clear)
            case .ready(let songs) where songs.isEmpty: ContentUnavailableView.search(text: keyword).listRowBackground(Color.clear)
            case .ready(let songs):
                ForEach(songs, id: \.key) { found in
                    Button { pick(found) } label: { SongRow(song: found, showsDuration: true, isSelecting: true) {} }
                }
            }
        }
        .listStyle(.plain)
        .searchable(text: $keyword, placement: .navigationBarDrawer(displayMode: .always), prompt: "歌名、歌手")
        .onSubmit(of: .search) { attempt += 1 }
        .navigationTitle("选一首对得上的")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: attempt) { await search() }
    }

    private func search() async {
        let text = keyword.trimmed
        guard !text.isEmpty else { return state = .ready([]) }
        state = .loading
        do {
            let songs = try await app.core.catalog.search(platform: .netease, keyword: text, kind: .songs, page: 0, cursor: nil, serverId: nil).songs
            // 等的时候又搜了别的词，这份就不要了
            if !Task.isCancelled { state = .ready(songs) }
        } catch {
            if !Task.isCancelled, !error.isCancellation { state = .failed(error.kind) }
        }
    }
}
