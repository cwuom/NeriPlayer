import NeriCore
import SwiftUI

/// 媒体库的漫游分区：上面是漫游卡片，下面是按心情、场景和类型自动凑成的歌单
struct RoamingShelf: View {
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @State private var sheet: RoamingSourcesSheet.Purpose?
    /// 选好要预处理的歌，等面板收完再打开下一个
    @State private var prepared: [Song] = []
    @State private var width: CGFloat = 0
    /// 字调大时一排少放几张
    @ScaledMetric(relativeTo: .footnote) private var least: CGFloat = 150

    var body: some View {
        let model = app.localRoaming
        VStack(spacing: 28) {
            // 从这么宽起，卡片改成左右两半
            LocalRoamingCard(isWide: width >= 640, openSources: { sheet = $0 }).padding(.horizontal, 20)
                .disabled(model.picked != nil)
                .opacity(model.picked == nil ? 1 : 0.45)
            if let albums = model.overview?.albums, !albums.isEmpty {
                VStack(alignment: .leading, spacing: 12) {
                    SectionTitle("自动歌单") {
                        if model.picked == nil { Button { withAnimation(Motion.snappy) { model.beginPicking() } } label: { Text("多选").easyToTap() } }
                    }
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: least), spacing: 10)], spacing: 10) {
                        ForEach(albums, id: \.pick) { card($0, model) }
                    }
                    .padding(.horizontal, 20)
                }
                .transition(.opacity)
            }
        }
        .padding(.top, 4)
        .frame(maxWidth: .infinity)
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
        .animation(Motion.snappy, value: model.picked)
        .haptic(.selection, trigger: model.picked)
        .task { await model.watch() }
        .task(id: Picking(picked: model.picked, albums: model.picked == nil ? [] : model.overview?.albums ?? [])) { await model.refreshPicked() }
        .sheet(item: $sheet, onDismiss: openPreparing) { purpose in
            RoamingSourcesSheet(purpose: purpose) { chosen in
                if purpose == .scope { model.choose(model.state.pick.with(sources: chosen)) } else { prepared = model.prepare(chosen) }
            }
        }
    }

    /// 选的或者歌单变了，都要重新合一次歌
    private struct Picking: Equatable {
        let picked: Set<RoamingPick>?
        let albums: [RoamingAlbum]
    }

    @ViewBuilder
    private func card(_ album: RoamingAlbum, _ model: LocalRoamingModel) -> some View {
        let name = album.pick.label(model.feelings), title = Text(verbatim: name), detail = Text("\(Int(album.songCount)) 首")
        let record = RecordCard(
            cover: album.coverUrl, symbol: "waveform", title: title, detail: detail, isSpinning: model.state.running == album.pick && app.player.isAdvancing
        )
        if let picked = model.picked {
            let isOn = picked.contains(album.pick)
            Button { model.togglePick(album.pick) } label: { record.overlay { PickMark(isOn: isOn) } }
                .buttonStyle(RecordStyle())
                .accessibilityAddTraits(isOn ? .isSelected : [])
        } else {
            NavigationLink(value: Route.roamingAlbum(album.pick)) { record }
                .buttonStyle(RecordStyle())
                .heldMenu(covers: [album.coverUrl].compactMap(\.self), symbol: "waveform", title: title, detail: detail) {
                    Button("多选", systemImage: "checklist") { withAnimation(Motion.snappy) { model.beginPicking(album.pick) } }
                    Button("开始漫游", systemImage: "play") { model.start(album.pick) }
                    Button("存为本地歌单", systemImage: "square.and.arrow.down.on.square") {
                        app.perform { app.saveAsPlaylist(try await app.core.localRoaming.albumSongs(album: album.pick), name: name) }
                    }
                }
        }
    }

    private func openPreparing() {
        guard !prepared.isEmpty else { return }
        router.preparing = PrepareRequest(songs: prepared, needs: [.mood])
        prepared = []
    }
}

/// 卡片右下角的勾，选中时整张卡片描一圈。放在歌曲数那一行，长名字不会被它压住
private struct PickMark: View {
    let isOn: Bool

    var body: some View {
        Image(systemName: isOn ? "checkmark.circle.fill" : "circle")
            .font(.system(size: 18, weight: .medium))
            .foregroundStyle(isOn ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
            .background { if isOn { Circle().fill(.background).padding(2) } }
            .contentTransition(.symbolEffect(.replace))
            .padding(7)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
            .background { if isOn { RoundedRectangle(cornerRadius: 16, style: .continuous).strokeBorder(.tint, lineWidth: 1.5) } }
    }
}

/// 多选自动歌单时媒体库换上的顶栏和底下的操作
struct RoamingPicking: ViewModifier {
    let isShown: Bool
    @Binding var barHeight: CGFloat
    @Environment(AppModel.self) private var app
    @Environment(\.horizontalSizeClass) private var sizeClass

    func body(content: Content) -> some View {
        let model = app.localRoaming
        content
            .toolbar {
                if isShown {
                    ToolbarItem(placement: .topBarLeading) {
                        // 用图标：德语、俄语的这两个字很长，会把选了几个挤得看不见
                        let isAll = model.picked?.count == model.overview?.albums.count
                        Button(isAll ? "取消全选" : "全选", systemImage: isAll ? "checklist.unchecked" : "checklist.checked", action: model.pickAll)
                            .accessibilityRemoveTraits(.isSelected)
                    }
                    ToolbarItem(placement: .topBarTrailing) { Button("完成", action: stop) }
                }
            }
            // 底下换成批量操作，不和页签、迷你播放器叠三层
            .toolbarVisibility(isShown && sizeClass != .regular ? .hidden : .automatic, for: .tabBar)
            .overlay(alignment: .bottom) {
                if isShown {
                    BatchBar(songs: model.pickedSongs, height: $barHeight, onDone: { _ in stop() }) {
                        BatchButton("存为歌单", symbol: "square.and.arrow.down.on.square", action: model.savePicked)
                    }
                }
            }
            .animation(Motion.snappy, value: isShown)
    }

    private func stop() { withAnimation(Motion.snappy) { app.localRoaming.stopPicking() } }
}

/// 选心情、场景、类型和范围，然后开始。分析过的歌不够时换成预处理的入口
private struct LocalRoamingCard: View {
    let isWide: Bool
    let openSources: (RoamingSourcesSheet.Purpose) -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var stage = MoodStage(position: 0)

    var body: some View {
        let model = app.localRoaming, state = model.state, overview = model.overview
        let isLocked = overview?.isReady == false, chosen = model.feelings.firstIndex { $0.name == state.pick.feeling } ?? 0
        let tone = isLocked ? app.accentColor : model.feelings[chosen].mood?.color ?? app.accentColor
        let shape = RoundedRectangle(cornerRadius: 22, style: .continuous)
        Group {
            if isWide {
                HStack(spacing: 0) {
                    top(model, overview, isLocked).frame(maxWidth: .infinity)
                    bottom(model, overview, chosen, isLocked).frame(maxWidth: .infinity)
                }
                .padding(.vertical, 6)
            } else {
                VStack(spacing: 14) {
                    top(model, overview, isLocked)
                    bottom(model, overview, chosen, isLocked)
                }
            }
        }
        .padding(.vertical, 16)
        .background {
            shape
                .fill(LinearGradient(colors: [.wash(tone), .wash(tone, turn: 0.13)], startPoint: .topLeading, endPoint: .bottomTrailing))
                .overlay { shape.strokeBorder(.primary.opacity(0.05), lineWidth: 0.5) }
        }
        .clipShape(shape)
        .animation(Motion.gentle, value: state)
        .animation(Motion.gentle, value: isLocked)
    }

    // MARK: 上半：在漫游什么，和音柱

    private func top(_ model: LocalRoamingModel, _ overview: RoamingOverview?, _ isLocked: Bool) -> some View {
        let state = model.state
        return VStack(alignment: .leading, spacing: 16) {
            // 特大字号时一行放不下，数字换到下面
            let row = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: 12))
            row {
                title(model, isLocked).font(.headline).lineLimit(state.running == nil ? 2 : 1).contentTransition(.opacity).accessibilityAddTraits(.isHeader)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if let overview, overview.isReady {
                    Text("\(Int(overview.matches)) 首符合").font(.subheadline).foregroundStyle(.secondary).monospacedDigit()
                        .contentTransition(.numericText(value: Double(overview.matches))).lineLimit(1).layoutPriority(1)
                }
            }
            MoodBars(
                stage: stage, moods: isLocked ? [nil] : model.feelings.map(\.mood), accent: app.accentColor, lit: lit(overview),
                energy: isLocked ? 0.92 : Self.energy(state.pick.scene), isRoaming: state.running != nil, isPlaying: app.player.isAdvancing
            )
            .frame(height: isWide ? 168 : 96)
        }
        .padding(.horizontal, 18)
    }

    private func title(_ model: LocalRoamingModel, _ isLocked: Bool) -> Text {
        if let running = model.state.running { return Text("正在漫游 · \(running.label(model.feelings))") }
        return isLocked ? Text("本地漫游") : Text("今天是什么心情")
    }

    /// 一首歌一根。范围小、不用三十首就够时按比例算，够了总是全部亮着
    private func lit(_ overview: RoamingOverview?) -> Double {
        guard let overview else { return 0 }
        return overview.isReady ? Double(MoodContour.count) : Double(MoodContour.count) * Double(overview.analyzed) / Double(max(1, overview.required))
    }

    private static func energy(_ scene: String?) -> Double {
        switch scene {
        case "WORKOUT": 1
        case "CAFE": 0.84
        case "STUDY": 0.76
        case "SLEEP": 0.58
        default: 0.92
        }
    }

    // MARK: 下半：选择和开始

    private func bottom(_ model: LocalRoamingModel, _ overview: RoamingOverview?, _ chosen: Int, _ isLocked: Bool) -> some View {
        let pick = model.state.pick
        return VStack(spacing: 0) {
            if let overview, isLocked {
                RoamingShortage(overview: overview, least: model.leastSongs).padding(.horizontal, 18).padding(.bottom, 6)
            } else {
                MoodDial(stage: stage, words: model.feelings.map { $0.mood?.title ?? "都可以" }, selection: chosen) {
                    model.choose(pick.with(feeling: model.feelings[$0].name))
                }
                .padding(.bottom, 12)
                choices(model, overview?.kinds ?? [])
            }
            scope(pick)
            Group {
                if let overview, isLocked {
                    // 歌本来就太少时预处理也没用，不给入口
                    if !overview.isTooSmall { PillButton("选歌单预处理", symbol: "clock.badge.checkmark", isProminent: true) { openSources(.prepare) } }
                } else if model.state.running != nil {
                    PillButton("结束漫游", symbol: "stop.fill") { model.stop() }
                } else {
                    PillButton("开始漫游", symbol: "play.fill", isProminent: true) { model.start() }.disabled(model.state.isStarting || (overview?.matches ?? 0) == 0)
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 6)
        }
    }

    private func choices(_ model: LocalRoamingModel, _ kinds: [String]) -> some View {
        let pick = model.state.pick
        return Grid(alignment: .leading, horizontalSpacing: 4, verticalSpacing: 10) {
            row("场景") {
                ForEach(model.scenes, id: \.self) { scene in
                    Chip(title: Text(RoamingText.scene(scene)), isSelected: pick.scene == scene, idle: Self.frost) { model.choose(pick.with(scene: pick.scene == scene ? nil : scene)) }
                }
            }
            if !kinds.isEmpty {
                row("类型") {
                    ForEach(kinds, id: \.self) { kind in
                        Chip(title: Text(RoamingText.kind(kind)), isSelected: pick.kinds.contains(kind), idle: Self.frost) { model.choose(pick.with(kinds: pick.kinds.symmetricDifference([kind]))) }
                    }
                }
            }
        }
    }

    /// 前面是这一排选什么，后面的能左右滑
    private func row(_ title: LocalizedStringKey, @ViewBuilder _ chips: () -> some View) -> some View {
        GridRow {
            Text(title).font(.footnote.weight(.semibold)).foregroundStyle(.secondary).lineLimit(1).fixedSize().padding(.leading, 18)
            ScrollView(.horizontal) { HStack(spacing: 8) { chips() } }
                .contentMargins(.leading, 10, for: .scrollContent)
                .contentMargins(.trailing, 16, for: .scrollContent)
                .scrollIndicators(.hidden)
                .mask { LinearGradient(stops: [.init(color: .clear, location: 0), .init(color: .black, location: 0.04)], startPoint: .leading, endPoint: .trailing) }
        }
    }

    private func scope(_ pick: RoamingPick) -> some View {
        Button { openSources(.scope) } label: {
            HStack(spacing: 6) {
                Text("漫游范围").foregroundStyle(.secondary)
                Spacer(minLength: 12)
                pick.sources.isEmpty ? Text("全部歌曲") : Text("\(pick.sources.count) 个歌单")
                Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary).accessibilityHidden(true)
            }
            .font(.subheadline)
            .lineLimit(1)
            .padding(.horizontal, 18)
            .frame(minHeight: 48)
            .contentShape(.rect)
        }
        .buttonStyle(.pressable(0.98))
    }

    /// 渐变底上的小部件都垫半透明的页面底色，比压一层灰通透
    private static let frost = AnyShapeStyle(Color(.systemBackground).opacity(0.58))
}

/// 分析了多少首、要多少首。上面亮着的音柱和这里的数字是一回事
private struct RoamingShortage: View {
    let overview: RoamingOverview
    let least: Int
    @Environment(AppModel.self) private var app

    var body: some View {
        let progress = app.preparer.progress
        VStack(alignment: .leading, spacing: 2) {
            if !overview.isTooSmall {
                HStack(alignment: .firstTextBaseline, spacing: 0) {
                    Text(overview.analyzed, format: .number).contentTransition(.numericText(value: Double(overview.analyzed)))
                    Text(verbatim: "/\(overview.required)").foregroundStyle(.secondary)
                }
                .font(.largeTitle.weight(.bold))
                .monospacedDigit()
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("已分析 \(Int(overview.analyzed))/\(Int(overview.required)) 首")
            }
            HStack {
                overview.isTooSmall ? Text("歌太少了，至少要 \(least) 首") : Text("分析过的歌还不够")
                Spacer(minLength: 8)
                if !progress.isEmpty, !progress.isDone { Text("预处理 \(progress.finished)/\(progress.total)").monospacedDigit().contentTransition(.numericText()).layoutPriority(1) }
            }
            .font(.subheadline)
            .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}
