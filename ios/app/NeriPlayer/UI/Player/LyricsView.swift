import NeriCore
import SwiftUI

/// 歌词页：当前句逐字点亮，远处的句子变淡变虚，手指一碰就恢复清晰、停止跟随
struct LyricsView: View {
    let horizontalPadding: CGFloat
    /// 平板离眼睛远，字要大一些
    var scale: CGFloat = 1
    /// 停在封面页时先在底下备好，这时为假：照样跟着歌走，但不做动画、不逐帧刷新
    var isShown = true

    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @Environment(\.scenePhase) private var scenePhase
    @State private var active: Int?
    @State private var isBrowsing = false
    @State private var resumeTask: Task<Void, Never>?
    @State private var tapTask: Task<Void, Never>?
    /// 正在选句子时才有
    @State private var pick: LyricPick?
    @State private var places = LyricPlaces()
    @State private var waking = LyricWaking()
    /// 已经搭好了几行，从当前句往外数；空的表示都能搭了
    @State private var built: Int? = 0
    /// 会一次选几句了就不再提示
    @AppStorage("lyricPickLearned") private var knowsPicking = false

    private var model: LyricsModel { app.lyrics }

    var body: some View {
        Group {
            switch model.state {
            case .loading:
                LyricsPlaceholder().padding(.horizontal, horizontalPadding).frame(maxHeight: .infinity)
            case .failed(let kind):
                FailureView(kind: kind) { model.reload() }
            case .ready(let value) where value.lines.isEmpty:
                empty
            case .ready(let value):
                list(synced: value.isSynced)
                    .overlay(alignment: .bottomTrailing) {
                        if pick == nil { optionsButton.padding(.trailing, max(12, horizontalPadding - 8)).padding(.bottom, 6).transition(.opacity) }
                    }
                    .overlay(alignment: .bottom) {
                        if let song = app.player.song, let pick { pickBar(song, pick).transition(.move(edge: .bottom).combined(with: .opacity)) }
                    }
            }
        }
        .onChange(of: app.player.song?.key) {
            active = nil
            pick = nil
            places.frames = [:]
            isBrowsing = false
            built = 0
        }
        .task(id: app.player.song?.key) { model.need() }
        .task(id: BuildKey(song: app.player.song?.key, isReady: model.hasCurrent)) { await build() }
        .task(id: FollowKey(model: AnyHashable(model.followKey), browsing: isBrowsing, asleep: scenePhase == .background)) {
            // 锁着屏看不见，不用跟着歌走
            guard scenePhase != .background else { return }
            // 滚动动画需要时间，提前一点切，唱到时正好就位；歌词本来就提前显示时不用再加
            await model.follow(lead: lead) { if $0 != active { active = $0 } }
        }
        .onChange(of: scenePhase) { was, _ in
            // 回来的第一眼就该是正在唱的那句，不能看着它滚过去
            guard was == .background, model.state.value?.isSynced == true else { return }
            waking.isOn = true
            active = model.row(at: model.positionMs + lead)
            Task {
                try? await Task.sleep(for: .milliseconds(50))
                waking.isOn = false
            }
        }
        .transaction { if !isShown || waking.isOn { $0.disablesAnimations = true } }
        .onChange(of: isShown, initial: true) { was, isShown in
            if isShown {
                // 刚关掉又马上打开时还没来得及收，这里收掉，不然会一直停在选句的样子
                resumeTask?.cancel()
                (pick, isBrowsing) = (nil, false)
            } else if was {
                // 下次打开从正在唱的那句看起，不停在刚才翻到的地方。等淡出去了再动，不然会看见它跳
                resumeTask?.cancel()
                resumeTask = Task {
                    try? await Task.sleep(for: .seconds(0.7))
                    if !Task.isCancelled { (pick, isBrowsing) = (nil, false) }
                }
            }
        }
        .keepsScreenAwake(isShown && app.settings.keepScreenOn)
    }

    private struct FollowKey: Equatable { var model: AnyHashable; var browsing: Bool; var asleep: Bool }

    private var lead: Int64 { max(0, 220 - max(0, model.offsetMs)) }

    @ViewBuilder
    private var empty: some View {
        if app.player.song?.isStation == true { ContentUnavailableView("电台没有歌词", systemImage: "radio") } else { missing }
    }

    private var missing: some View {
        ContentUnavailableView {
            Label("没有找到歌词", systemImage: "quote.bubble")
        } description: {
            Text("纯音乐，或者还没有人上传")
        } actions: {
            Button("自己找一份") { open(.lyricSearch) }.buttonStyle(.bordered).buttonBorderShape(.capsule)
        }
    }

    private var optionsButton: some View {
        Button { open(.lyrics) } label: {
            Image(systemName: "textformat.size")
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(.white.opacity(0.85))
                .frame(width: 36, height: 36)
                .background(.white.opacity(0.14), in: .circle)
                .contentShape(.circle.inset(by: -6))
        }
        .buttonStyle(.pressable)
        .accessibilityLabel("歌词选项")
    }

    private func open(_ kind: SongSheetRequest.Kind) {
        guard let song = app.player.song else { return }
        router.songSheet = SongSheetRequest(kind: kind, song: song)
    }

    private func list(synced: Bool) -> some View {
        let settings = app.settings.lyrics, wish = app.mods.gestures[TouchArea.lyrics.rawValue]
        return ScrollViewReader { scroller in
            ScrollView {
                // 几百行文字，懒加载只排看得见的
                LazyVStack(alignment: .leading, spacing: 24 * scale * settings.scale * settings.lineSpacing) {
                    ForEach(model.rows) { row in
                        Group { if isBuilt(row.id) { line(row, synced: synced) } else { Color.clear.frame(height: rowEstimate) } }
                            // 边距放在每一行上：放在外面的话，滚到某一行会把它的左边对齐到屏幕边
                            .padding(.horizontal, horizontalPadding)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .id(row.id)
                    }
                }
                .padding(.top, 40)
                .padding(.bottom, 260)
                .coordinateSpace(.named(Self.space))
                .gesture(hold(isEnabled: wish?.taken.contains(TouchKind.longPress) != true))
            }
            .scrollIndicators(.hidden)
            .mask { EdgeFade() }
            .onScrollPhaseChange { _, phase in
                if phase == .interacting || phase == .tracking { startBrowsing() } else if phase == .idle, isBrowsing { scheduleResume() }
            }
            .onChange(of: active) { if synced { align(scroller, isShown && !waking.isOn ? Motion.lyric : nil) } }
            // 上面几行刚从占位换成真的，高度会变，重新对准一次
            .onChange(of: built) { if synced, active != nil { align(scroller) } }
            .onChange(of: isBrowsing) { if synced { align(scroller, isShown ? Motion.lyric : nil) } }
            // 换成没有时间的歌词时可能翻到了别处，再换回来，唱到的还是同一句也要对准
            .onChange(of: model.version) {
                active = synced ? model.row(at: model.positionMs + lead) : nil
                if synced { align(scroller, isShown ? Motion.lyric : nil) }
            }
            .onAppear {
                guard synced else { return }
                active = model.row(at: model.positionMs + lead)
                if let active { scroller.scrollTo(active, anchor: Self.anchor) }
            }
        }
        .haptic(.selection, trigger: isBrowsing) { _, new in new && pick == nil }
        .haptic(.impact(weight: .medium), trigger: pick != nil) { _, new in new }
        .haptic(.selection, trigger: pick?.chosen) { old, new in old != nil && new != nil }
        .modTouches(.lyrics) { tapTask?.cancel() }
    }

    /// 对准正在唱的那句。第一句还没唱到时回到最上面，不然拖回开头以后还停在刚才的地方
    private func align(_ scroller: ScrollViewProxy, _ animation: Animation? = nil) {
        guard !isBrowsing, let row = active ?? model.rows.first?.id else { return }
        withAnimation(animation) { scroller.scrollTo(row, anchor: Self.anchor) }
    }

    // MARK: 分几帧搭

    /// 一屏歌词有十几行，一口气搭完手机上要占住主线程约 100 毫秒，正在放的动画会停住。
    /// 从正在唱的那句往外，一帧只搭一行，淡入时看不出先后
    private func build() async {
        guard model.hasCurrent, built != nil else { return }
        for count in 1...Self.steps {
            try? await Task.sleep(for: .milliseconds(16))
            guard !Task.isCancelled else { return }
            built = count
        }
        built = nil
    }

    private struct BuildKey: Hashable { var song: String?; var isReady: Bool }

    private func isBuilt(_ row: Int) -> Bool {
        guard let built else { return true }
        return LyricBuild.order(of: row, around: active ?? 0) <= built
    }

    /// 还没搭的行先占个位置，大约是一行歌词加翻译的高度
    private var rowEstimate: CGFloat { 33 * scale * app.settings.lyrics.scale }
    private static let steps = 24

    private func line(_ row: LyricRow, synced: Bool) -> some View {
        LyricRowView(
            row: row, distance: synced ? distance(row.id) : nil, isBrowsing: isBrowsing, isPicked: pick?.chosen.contains(row.id), isShown: isShown, scale: scale,
            settings: app.settings.lyrics
        ) {
            // 长按松手时按钮也会算点了一下，那一下不能把刚选的又取消掉
            guard pick?.isHeld != true, places.releasedAt.duration(to: .now) > .milliseconds(150) else { return }
            if pick != nil { toggle(row.id) } else if synced { tapped(row) }
        }
        // 不加的话，滚动时系统每一帧都把看得见的歌词重新描一遍；加了以后描一次，之后只移动
        .geometryGroup()
        .accessibilityAction(named: "选几句歌词") {
            startPicking(row.id)
            // 这样进来的没有手指按着，不说松手的话，后面点哪一句都不算数
            pick?.lift()
        }
        .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.space)) } action: { places.frames[row.id] = row.isInterlude ? nil : $0 }
        // 离开屏幕以后位置就不更新了，留着会和看得见的几句重叠
        .onDisappear { places.frames[row.id] = nil }
    }

    /// 长按开始选，不松手往下拖就连着选
    private func hold(isEnabled: Bool) -> LyricHold {
        LyricHold(space: Self.space, isEnabled: isEnabled) { point in
            if let row = places.row(at: point) { startPicking(row) }
        } moved: { point in
            if let row = places.row(at: point) { withAnimation(Motion.snappy) { pick?.move(to: row, in: model.rows) } }
        } lifted: {
            places.releasedAt = .now
            pick?.lift()
            hintOnce()
        }
    }

    /// 模组接手了双击时要等一会儿才算数，不然双击的第一下就跳过去了
    private func tapped(_ row: LyricRow) {
        guard app.mods.gestures[TouchArea.lyrics.rawValue]?.taken.contains(TouchKind.doubleTap) == true else { return play(from: row) }
        tapTask?.cancel()
        let song = app.player.song?.key
        tapTask = Task {
            try? await Task.sleep(for: .seconds(TouchTrackRecognizer.doubleTapGap))
            // 等的时候换了歌就不点了，点的是上一首的歌词
            if !Task.isCancelled, app.player.song?.key == song { play(from: row) }
        }
    }

    // MARK: 选句子

    nonisolated private static let space = "lyrics"

    /// 选的时候不跟着歌往下滚，也不会一会儿就自己滚回去
    private func startPicking(_ row: Int) {
        startBrowsing()
        withAnimation(Motion.snappy) { pick = LyricPick(startingAt: row, in: model.rows, extending: pick) }
    }

    private func toggle(_ row: Int) {
        withAnimation(Motion.snappy) { pick?.toggle(row) }
        if pick?.chosen.isEmpty == true { stopPicking() }
        hintOnce()
    }

    private func stopPicking() {
        withAnimation(Motion.snappy) { pick = nil }
        scheduleResume()
    }

    private func hintOnce() {
        guard !knowsPicking, let count = pick?.chosen.count else { return }
        if count > 1 { knowsPicking = true } else { app.show("再点几句，或者按住往下拖，可以一起选", symbol: "hand.tap") }
    }

    private func pickBar(_ song: Song, _ pick: LyricPick) -> some View {
        let chosen = model.rows.filter { pick.chosen.contains($0.id) }
        return LyricPickBar(song: song, rows: chosen, hasTranslation: model.rows.contains { $0.translation != nil }, close: stopPicking) {
            open(.lyricCard(chosen.lyricCard(for: song)))
            stopPicking()
        }
        .padding(.horizontal, max(10, horizontalPadding - 14))
        .padding(.bottom, 4)
    }

    /// 当前句停在偏上的位置，下面留出要唱的几句
    private static let anchor = UnitPoint(x: 0, y: 0.24)

    private func distance(_ index: Int) -> Int {
        guard let active else { return index + 1 }
        return index - active
    }

    private func play(from row: LyricRow) {
        app.player.seek(to: max(0, row.startMs - model.offsetMs))
        app.player.controller.resume()
        stopBrowsing()
        active = row.id
    }

    // MARK: 手动翻看

    private func startBrowsing() {
        resumeTask?.cancel()
        if !isBrowsing { withAnimation(Motion.gentle) { isBrowsing = true } }
    }

    private func scheduleResume() {
        resumeTask?.cancel()
        guard pick == nil else { return }
        resumeTask = Task {
            try? await Task.sleep(for: .seconds(2.8))
            if !Task.isCancelled { stopBrowsing() }
        }
    }

    private func stopBrowsing() {
        resumeTask?.cancel()
        withAnimation(Motion.gentle) { isBrowsing = false }
    }
}

/// 刚从后台回来，正在一步到位地对准。只给动画看，改了不用重画
private final class LyricWaking { var isOn = false }

/// 封面页上正在唱的这一句。高度固定，有没有歌词都不会让封面上下跳
struct CoverLyricLine: View {
    @Environment(AppModel.self) private var app
    @Environment(\.scenePhase) private var scenePhase
    @State private var text: String?
    @State private var waking = LyricWaking()
    let open: () -> Void

    var body: some View {
        let model = app.lyrics
        Button(action: open) {
            ZStack(alignment: .leading) {
                if let text {
                    Text(verbatim: text).id(text).transition(.blurReplace)
                }
            }
            .font(.subheadline.weight(.medium))
            .foregroundStyle(.white.opacity(0.8))
            .lineLimit(1)
            .frame(maxWidth: .infinity, minHeight: 24, maxHeight: 24, alignment: .leading)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityHidden(text == nil)
        .task(id: app.player.song?.key) {
            text = nil
            model.need()
        }
        .task(id: FollowKey(model: AnyHashable(model.followKey), asleep: scenePhase == .background)) {
            // 锁着屏看不见，不用跟着歌走
            guard scenePhase != .background else { return waking.isOn = true }
            await model.follow(lead: Self.lead) { index in
                let line = line(index)
                if line != text { withAnimation(waking.isOn ? nil : Motion.gentle) { text = line } }
                waking.isOn = false
            }
        }
        .onChange(of: scenePhase) { was, _ in
            // 回来的第一眼就该是正在唱的那句
            if was == .background, model.state.value?.isSynced == true { text = line(model.row(at: model.positionMs + Self.lead)) }
        }
    }

    private static let lead: Int64 = 120

    private struct FollowKey: Equatable { var model: AnyHashable; var asleep: Bool }

    private func line(_ index: Int?) -> String? {
        index.flatMap { app.lyrics.rows[$0].isInterlude ? nil : app.lyrics.rows[$0].text }
    }
}

private struct LyricRowView: View {
    let row: LyricRow
    /// 和当前句隔几行；nil 表示没有时间，全部正常显示
    let distance: Int?
    let isBrowsing: Bool
    /// 选句子时这一句选上了没有；没在选时是空的
    let isPicked: Bool?
    let isShown: Bool
    let scale: CGFloat
    let settings: LyricSettings
    let tap: () -> Void

    @Environment(AppModel.self) private var app
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var isActive: Bool { distance == 0 }

    var body: some View {
        if row.isInterlude {
            Interlude(row: row, isActive: isActive && isShown)
                .frame(height: isActive ? 34 : 0, alignment: .leading)
                .opacity(isActive ? 1 : 0)
                .animation(Motion.lyric, value: isActive)
                .accessibilityHidden(true)
        } else {
            Button(action: tap) {
                VStack(alignment: .leading, spacing: 7 * settings.lineSpacing) {
                    line.font(.system(size: 27 * scale * settings.scale, weight: .bold))
                    if settings.showsRomanized, let romanized = row.romanized { secondary(romanized, size: 15) }
                    if settings.showsTranslation, let translation = row.translation { secondary(translation, size: 17) }
                }
                .multilineTextAlignment(.leading)
                // 折成几行时也跟着松开
                .lineSpacing(max(0, settings.lineSpacing - 1) * 9 * scale * settings.scale)
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(.rect)
            }
            .buttonStyle(.pressable(0.97))
            .opacity(opacity)
            .scaleEffect(isActive || distance == nil || reduceMotion ? 1 : 0.95, anchor: .leading)
            .blur(radius: blur)
            .background {
                if isPicked == true {
                    RoundedRectangle(cornerRadius: 16).fill(.white.opacity(0.17)).padding(.horizontal, -12).padding(.vertical, -9).transition(.opacity.combined(with: .scale(scale: 0.97)))
                }
            }
            .animation(Motion.lyric, value: distance)
            .animation(Motion.gentle, value: isBrowsing)
            .accessibilityAddTraits(isPicked ?? isActive ? .isSelected : [])
        }
    }

    private func secondary(_ text: String, size: CGFloat) -> some View {
        Text(verbatim: text)
            .font(.system(size: size * scale * settings.scale * settings.translationScale, weight: .medium))
            .opacity(isActive || distance == nil ? 0.72 : 0.6)
    }

    @ViewBuilder
    private var line: some View {
        if isActive, isPicked == nil, !row.words.isEmpty {
            // 只有当前句逐帧刷新，其余都是静态文字
            SungText(text: text, isRunning: isShown && app.player.isAdvancing)
        } else {
            text
        }
    }

    private var text: Text {
        guard !row.words.isEmpty else { return Text(verbatim: row.text) }
        return row.words.enumerated().reduce(Text(verbatim: "")) { result, item in
            let (index, word) = item
            return Text("\(result)\(Text(verbatim: word.text).customAttribute(WordTime(index: index, start: word.start, end: word.end, held: reduceMotion ? nil : word.held)))")
        }
    }

    private var opacity: Double {
        if let isPicked { return isPicked ? 1 : 0.55 }
        guard let distance else { return 0.95 }
        if distance == 0 { return 1 }
        if isBrowsing { return 0.7 }
        return distance < 0 ? 0.32 : max(0.28, 0.5 - Double(distance) * 0.05)
    }

    private var blur: CGFloat {
        guard settings.blur > 0, let distance, distance != 0, !isBrowsing, isPicked == nil, !reduceMotion else { return 0 }
        return min(1, CGFloat(abs(distance)) * 0.234) * settings.blur
    }
}

/// 正在唱的那一句。看不见的那份只管占位置，点亮的那份盖在上面：每走一下只重画，不重新排版
private struct SungText: View {
    let text: Text
    let isRunning: Bool

    var body: some View {
        aligned(text).hidden().overlay { Lit(text: text, isRunning: isRunning) }
    }

    private struct Lit: View {
        let text: Text
        let isRunning: Bool
        @Environment(AppModel.self) private var app
        @Environment(\.scenePhase) private var scenePhase
        @State private var clock = LyricClock()

        var body: some View {
            // 暂停时钟不走，拖了进度也要重画一次
            let _ = (clock.beat, app.player.seeks)
            aligned(text.textRenderer(WordHighlighter(time: Double(app.lyrics.positionMs))))
                .onChange(of: isRunning && scenePhase != .background, initial: true) { _, runs in clock.set(running: runs) }
                .onDisappear { clock.set(running: false) }
        }
    }
}

/// 两份文字要给一样的宽度，折行才会一样
private func aligned(_ text: some View) -> some View { text.frame(maxWidth: .infinity, alignment: .topLeading) }

nonisolated struct WordTime: TextAttribute, Hashable {
    /// 在这一句里的第几个。有的歌词给好几个音节写了一样的时间，光看时间会当成同一个
    let index: Int
    let start: Double
    let end: Double
    var held: HeldWord?
}

/// 逐字点亮：没唱到的字压暗，正在唱的字按进度从左往右亮起并轻轻抬高，拖长音的词逐字放大、发光
nonisolated struct WordHighlighter: TextRenderer {
    var time: Double
    /// 一个字抬到位要多久，和 `time` 同一个单位
    var riseDuration = 700.0

    /// 光晕和放大的字会超出文字自己的范围，不留出来会被裁掉
    var displayPadding: EdgeInsets { EdgeInsets(top: Self.room, leading: Self.room, bottom: Self.room, trailing: Self.room) }

    private static let room = 14.0
    private static let lift = 1.8

    /// 抬了多少，1 是到位。每个字用一样久，跟唱多长没关系：中文一个字常常不到 0.2 秒，
    /// 跟着字长走会一个个往上蹦，用一样久前后的字才接得上。起步和停下都是慢慢的
    func rise(of word: WordTime) -> Double {
        let passed = (time - word.start) / riseDuration
        guard passed > 0 else { return 0 }
        guard passed < 1 else { return 1 }
        let x = 7.5 * passed
        return 1 - (1 + x) * exp(-x)
    }

    func draw(layout: Text.Layout, in context: inout GraphicsContext) {
        let letters = letters(in: layout)
        for line in layout {
            let spans = spans(of: line)
            for run in line {
                guard let word = run[WordTime.self] else {
                    context.draw(run)
                    continue
                }
                let piece = Piece(run, of: letters[word])
                if let held = word.held, let span = spans[held.id] {
                    draw(run, word, piece, held, span, in: context)
                } else {
                    draw(run, word, piece, in: context)
                }
            }
        }
    }

    // MARK: 折成两排的音节

    private typealias Letters = ClosedRange<Text.Layout.CharacterIndex>

    /// 每个音节从第几个字到第几个字。只有一排时不会断开，不用算
    private func letters(in layout: Text.Layout) -> [WordTime: Letters] {
        guard layout.count > 1 else { return [:] }
        var letters: [WordTime: Letters] = [:]
        for run in layout.joined() {
            guard let word = run[WordTime.self], let first = run.characterIndices.min(), let last = run.characterIndices.max() else { continue }
            let known = letters[word] ?? first...last
            letters[word] = min(known.lowerBound, first)...max(known.upperBound, last)
        }
        return letters
    }

    /// 一个音节折成两排后的其中一段。前面那段唱完才轮到后面，不能两排一起亮
    private struct Piece {
        var lettersBefore = 0
        var start = 0.0
        var length = 1.0

        init(_ run: Text.Layout.Run, of syllable: Letters?) {
            guard let syllable, let first = run.characterIndices.min(), let last = run.characterIndices.max() else { return }
            let count = Double(syllable.lowerBound.distance(to: syllable.upperBound) + 1)
            lettersBefore = syllable.lowerBound.distance(to: first)
            start = Double(lettersBefore) / count
            length = Double(first.distance(to: last) + 1) / count
        }
    }

    private func progress(_ word: WordTime, _ piece: Piece) -> Double {
        let sung = (time - word.start) / max(1, word.end - word.start)
        return min(1, max(0, (sung - piece.start) / piece.length))
    }

    private func draw(_ run: Text.Layout.Run, _ word: WordTime, _ piece: Piece, in context: GraphicsContext) {
        var layer = context
        layer.translateBy(x: 0, y: -Self.lift * rise(of: word))
        light(run, progress(word, piece), in: layer) { layer, _ in layer.draw(run) }
    }

    /// 暗的一份垫在下面，亮的一份按进度从左往右露出来
    private func light(_ run: Text.Layout.Run, _ progress: Double, in layer: GraphicsContext, draw: (GraphicsContext, _ isLit: Bool) -> Void) {
        guard progress < 1 else { return draw(layer, true) }
        var dim = layer
        dim.opacity = 0.36
        draw(dim, false)
        guard progress > 0 else { return }
        let bounds = run.typographicBounds.rect.insetBy(dx: -2, dy: -6)
        let isRightToLeft = run.layoutDirection == .rightToLeft
        // 亮暗交界留一小段渐变，看起来是流过去的而不是一刀切
        let edge = min(0.5, 14 / max(1, bounds.width))
        let front = progress * (1 + edge)
        var lit = layer
        lit.clipToLayer { mask in
            mask.fill(Path(bounds.insetBy(dx: -Self.room, dy: -Self.room)), with: .linearGradient(
                Gradient(stops: [.init(color: .white, location: max(0, front - edge)), .init(color: .clear, location: min(1, front))]),
                startPoint: CGPoint(x: isRightToLeft ? bounds.maxX : bounds.minX, y: bounds.midY),
                endPoint: CGPoint(x: isRightToLeft ? bounds.minX : bounds.maxX, y: bounds.midY)
            ))
        }
        draw(lit, true)
    }

    // MARK: 拖长音的词

    /// 每个长音词在这一排里占的位置。折成两排的词各放大各的，共用一个中心会上下错开
    private func spans(of line: Text.Layout.Line) -> [Int: CGRect] {
        var spans: [Int: CGRect] = [:]
        for run in line {
            guard let held = run[WordTime.self]?.held else { continue }
            let rect = run.typographicBounds.rect
            spans[held.id] = spans[held.id]?.union(rect) ?? rect
        }
        return spans
    }

    private func draw(_ run: Text.Layout.Run, _ word: WordTime, _ piece: Piece, _ held: HeldWord, _ span: CGRect, in context: GraphicsContext) {
        let factor = HeldWord.swellFactor(width: span.width, peak: held.swellPeak, maximum: span.height * 0.2)
        let perGlyph = Double(run.characterIndices.count) / Double(max(1, run.count))
        light(run, progress(word, piece), in: context) { layer, isLit in
            for (index, glyph) in run.enumerated() {
                let motion = held.motion(of: Double(held.offset + piece.lettersBefore) + Double(index) * perGlyph, at: time)
                var place = layer
                let scale = 1 + motion.swell * factor
                place.translateBy(x: span.midX, y: span.maxY)
                place.scaleBy(x: scale, y: scale)
                place.translateBy(x: -span.midX, y: -span.maxY + Self.lift * (motion.drop - 1))
                if isLit, motion.glow > 0.01 {
                    place.addFilter(.shadow(color: .white.opacity(0.6 * min(1, motion.glow)), radius: 5 * motion.glow))
                }
                place.draw(glyph)
            }
        }
    }
}

/// 间奏的三个圆点，随时间依次亮起
private struct Interlude: View {
    let row: LyricRow
    let isActive: Bool
    @Environment(AppModel.self) private var app

    var body: some View {
        Ticking(every: 1 / 30, isRunning: isActive && app.player.isAdvancing) { _ in
            let length = max(1, Double(row.endMs - row.startMs))
            let progress = min(1, max(0, Double(app.lyrics.positionMs - row.startMs) / length))
            HStack(spacing: 9) {
                ForEach(0..<3, id: \.self) { dot in
                    let lit = min(1, max(0, progress * 3 - Double(dot)))
                    Circle().frame(width: 11, height: 11).opacity(0.28 + 0.72 * lit)
                }
            }
            .scaleEffect(1 + 0.08 * sin(progress * length / 1000 * 2.2), anchor: .leading)
            // 快结束时收拢，提示要开唱了
            .scaleEffect(progress > 0.96 ? max(0, (1 - progress) / 0.04) : 1)
        }
    }
}

/// 上下边缘渐隐
struct EdgeFade: View {
    var top = 36.0
    var bottom = 70.0

    var body: some View {
        VStack(spacing: 0) {
            LinearGradient(colors: [.clear, .black], startPoint: .top, endPoint: .bottom).frame(height: top)
            Rectangle()
            LinearGradient(colors: [.black, .clear], startPoint: .top, endPoint: .bottom).frame(height: bottom)
        }
    }
}

private struct LyricsPlaceholder: View {
    var body: some View {
        VStack(alignment: .leading, spacing: 26) {
            ForEach([0.82, 0.6, 0.9, 0.5, 0.72], id: \.self) { width in
                Capsule().fill(.white.opacity(0.13)).frame(height: 22).frame(maxWidth: .infinity).scaleEffect(x: width, anchor: .leading)
            }
        }
        .modifier(Breathing())
        .accessibilityLabel("正在载入歌词")
    }
}
