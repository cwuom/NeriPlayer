import NeriCore
import SwiftUI

/// 在歌词页上直接选句子。选中的是行号，换了歌就作废
struct LyricPick: Equatable {
    private(set) var chosen: Set<Int>
    /// 手指还按着：从哪一句开始拖的，拖之前已经选了哪些
    private var drag: (from: Int, before: Set<Int>)?

    /// 已经选了别的句子时，再长按一句就把中间的一起选上
    init(startingAt row: Int, in rows: [LyricRow], extending earlier: LyricPick? = nil) {
        let before = earlier?.chosen ?? []
        let near = before.min { abs($0 - row) < abs($1 - row) } ?? row
        chosen = before.union(Self.lines(from: near, to: row, in: rows))
        drag = (row, chosen)
    }

    static func == (a: LyricPick, b: LyricPick) -> Bool { a.chosen == b.chosen }

    mutating func move(to row: Int, in rows: [LyricRow]) {
        guard let drag else { return }
        chosen = drag.before.union(Self.lines(from: drag.from, to: row, in: rows))
    }

    mutating func lift() { drag = nil }

    var isHeld: Bool { drag != nil }

    mutating func toggle(_ row: Int) {
        if chosen.remove(row) == nil { chosen.insert(row) }
    }

    private static func lines(from a: Int, to b: Int, in rows: [LyricRow]) -> [Int] {
        let range = min(a, b)...max(a, b)
        return rows.filter { range.contains($0.id) && !$0.isInterlude }.map(\.id)
    }
}

/// 每一句排在哪里。滚动时一直在变，改了不用刷新界面
final class LyricPlaces {
    var frames: [Int: CGRect] = [:]
    /// 上一次长按是什么时候松手的
    var releasedAt = ContinuousClock.now - .seconds(1)

    /// 离手指最近的一句
    func row(at point: CGPoint) -> Int? {
        frames.min { gap($0.value, point) < gap($1.value, point) }?.key
    }

    private func gap(_ frame: CGRect, _ point: CGPoint) -> CGFloat { max(frame.minY - point.y, point.y - frame.maxY, 0) }
}

/// 长按以后接着拖。认出长按时系统会把这根手指从滚动和点按那里收走，松手不会再算点了一下
struct LyricHold: UIGestureRecognizerRepresentable {
    let space: String
    let isEnabled: Bool
    let began: (CGPoint) -> Void
    let moved: (CGPoint) -> Void
    let lifted: () -> Void

    /// 每一句自己是按钮，手指一落下它就认领了，不声明拦不住的话，长按永远轮不到
    final class Recognizer: UILongPressGestureRecognizer {
        override func canBePrevented(by other: UIGestureRecognizer) -> Bool { false }
    }

    func makeUIGestureRecognizer(context: Context) -> Recognizer {
        let recognizer = Recognizer()
        recognizer.minimumPressDuration = 0.35
        return recognizer
    }

    func updateUIGestureRecognizer(_ recognizer: Recognizer, context: Context) { recognizer.isEnabled = isEnabled }

    func handleUIGestureRecognizerAction(_ recognizer: Recognizer, context: Context) {
        let place = context.converter.location(in: .named(space))
        switch recognizer.state {
        case .began: began(place)
        case .changed: moved(place)
        case .ended, .cancelled, .failed: lifted()
        default: break
        }
    }
}

/// 选句子时底下的一条：选了几句、带不带翻译、复制、发文字、做成图片
struct LyricPickBar: View {
    let song: Song
    let rows: [LyricRow]
    let hasTranslation: Bool
    let close: () -> Void
    let makePicture: () -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        ViewThatFits(in: .horizontal) {
            bar(isRoomy: true)
            bar(isRoomy: false)
            // 字很大时只留下数字，两头的按钮不能被挤出去
            bar(isRoomy: false, count: Text(verbatim: "\(rows.count)"))
        }
        .foregroundStyle(.white)
        .buttonStyle(.pressable)
        .padding(7)
        .glassSurface(in: .capsule)
        .environment(\.colorScheme, .dark)
    }

    private func bar(isRoomy: Bool, count: Text? = nil) -> some View {
        HStack(spacing: 2) {
            Button(action: close) { icon("xmark") }.accessibilityLabel("取消")
            (count ?? Text("已选 \(rows.count) 句")).accessibilityLabel("已选 \(rows.count) 句").font(.subheadline.weight(.semibold).monospacedDigit()).contentTransition(.numericText()).lineLimit(1).fixedSize()
            Spacer(minLength: 6)
            if hasTranslation {
                let isOn = app.settings.lyricCard.showsTranslation
                Button { app.settings.lyricCard.showsTranslation.toggle() } label: { icon(isOn ? "character.bubble.fill" : "character.bubble") }
                    .accessibilityLabel("带翻译").accessibilityAddTraits(isOn ? .isSelected : [])
            }
            Button {
                copyText(text, app: app)
                close()
            } label: { icon("doc.on.doc") }.accessibilityLabel("复制")
            ShareLink(item: text.lyricQuote(from: song)) { icon("square.and.arrow.up") }.accessibilityLabel("发文字")
            Button(action: makePicture) {
                Label("做成图片", systemImage: "photo")
                    .labelStyle(PickLabelStyle(showsTitle: isRoomy))
                    .foregroundStyle(.black)
                    .background(.white, in: .capsule)
            }
        }
    }

    private struct PickLabelStyle: LabelStyle {
        let showsTitle: Bool

        func makeBody(configuration: Configuration) -> some View {
            HStack(spacing: 5) {
                configuration.icon
                if showsTitle { configuration.title.lineLimit(1).fixedSize() }
            }
            .font(.system(size: 14, weight: .semibold))
            .padding(.horizontal, showsTitle ? 14 : 12)
            .frame(height: 38)
            .accessibilityElement(children: .combine)
        }
    }

    private var text: String { rows.lyricText(withTranslation: app.settings.lyricCard.showsTranslation) }

    private func icon(_ symbol: String) -> some View {
        Image(systemName: symbol).font(.system(size: 15, weight: .semibold)).contentTransition(.symbolEffect(.replace)).frame(width: 38, height: 38).contentShape(.circle)
    }
}

/// 从歌词页直接打开的做图页面
struct LyricCardSheet: View {
    let song: Song
    let content: LyricCardContent
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            LyricCardDesigner(content: content, song: song)
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } } }
        }
    }
}

extension [LyricRow] {
    func lyricText(withTranslation: Bool) -> String {
        map { [$0.text, withTranslation ? $0.translation : nil].compactMap { $0 }.joined(separator: "\n") }.joined(separator: "\n")
    }

    func lyricCard(for song: Song) -> LyricCardContent {
        LyricCardContent(title: song.title, artist: song.artist, lines: map { .init(text: $0.text, translation: $0.translation) })
    }
}

extension String {
    /// 发出去的歌词后面带上是哪首歌
    func lyricQuote(from song: Song) -> String { "\(self)\n\n— \(song.title) · \(song.artist)" }
}
