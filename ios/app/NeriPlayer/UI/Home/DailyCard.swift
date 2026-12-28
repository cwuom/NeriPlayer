import NeriCore
import SwiftUI

/// 首页的每日推荐。点卡片看完整列表，点「播放全部」从第一首开始放
struct DailyCard: View {
    let state: Loadable<Shelf>
    let retry: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let songs = state.value?.songs ?? []
        FeatureCard(covers: distinctCovers(songs), isWaiting: state.isLoading, hint: detail(songs)) {
            HStack(spacing: 11) {
                DateLeaf()
                Text(ShelfId.dailySongs.title).font(.title3.weight(.bold)).lineLimit(typeSize.isAccessibilitySize ? 2 : 1).minimumScaleFactor(0.75)
            }
        } link: { label in
            NavigationLink(value: Route.shelf(.dailySongs)) { label }
        } action: {
            switch state {
            case .failed: FeaturePill(title: "重试", symbol: "arrow.clockwise", run: retry)
            case .loading: FeaturePill(title: "播放全部", symbol: "play.fill", isBusy: true) {}
            case .ready: FeaturePill(title: "播放全部", symbol: "play.fill") { app.player.play(songs) }.disabled(songs.isEmpty)
            }
        }
    }

    private func detail(_ songs: [Song]) -> Text {
        switch state {
        case .failed(let kind): Text(kind.text)
        case .loading: Text("正在为你加载首页推荐…")
        case .ready where songs.isEmpty: Text("这里还没有内容")
        case .ready: Text("为你挑了 \(songs.count) 首 · 每天 6:00 更新")
        }
    }
}

/// 还没登录时放在每日推荐的位置上，封面借正在流行的歌单
struct SignInCard: View {
    let covers: [String]
    /// 封面还在路上
    let isWaiting: Bool
    @State private var showsLogin = false

    var body: some View {
        FeatureCard(covers: covers, isWaiting: isWaiting, hint: Text("查看每日推荐和你的歌单")) {
            Text("登录网易云音乐").font(.title3.weight(.bold)).lineLimit(2).minimumScaleFactor(0.75)
        } link: { label in
            Button { showsLogin = true } label: { label }
        } action: {
            FeaturePill(title: "登录", symbol: "person.crop.circle.badge.plus") { showsLogin = true }
        }
        .sheet(isPresented: $showsLogin) { SignInSheet(site: .netease) }
    }
}

/// 日历上撕下来的一页：上面月份，下面日期
private struct DateLeaf: View {
    @Environment(\.locale) private var locale

    var body: some View {
        // 开着过了零点也要换
        TimelineView(.everyMinute) { context in
            VStack(spacing: 0) {
                Text(context.date, format: .dateTime.month(.abbreviated).locale(locale)).font(.system(size: 11, weight: .medium)).opacity(0.8)
                Text(verbatim: "\(Calendar.current.component(.day, from: context.date))").font(.system(size: 19, weight: .bold, design: .rounded))
            }
            .lineLimit(1)
            .minimumScaleFactor(0.7)
            .padding(.horizontal, 3)
            .frame(width: 44, height: 48)
            .background(.white.opacity(0.18), in: .rect(cornerRadius: 13, style: .continuous))
        }
        .accessibilityHidden(true)
    }
}

/// 封面铺底的大卡片：左边文字和一个白色按钮，右边叠着三张封面。
///
/// 按钮和整张卡片并排放，不嵌套在一起，点按钮时不会顺带打开卡片
private struct FeatureCard<Heading: View, Link: View, Action: View>: View {
    let covers: [String]
    /// 封面还没到时先留好位置，不然到了以后旁边的字要重新换行
    let isWaiting: Bool
    let hint: Text
    @ViewBuilder let heading: Heading
    @ViewBuilder let link: (AnyView) -> Link
    @ViewBuilder let action: Action
    @State private var tone = Fetched<CoverTone>()
    @Environment(\.homeCardHeight) private var height
    @ScaledMetric(relativeTo: .footnote) private var least: CGFloat = 176

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 22, style: .continuous), base = tone.tone(of: covers.first)?.base
        ZStack(alignment: .bottomLeading) {
            link(AnyView(face(base, shape))).buttonStyle(.pressable(0.98))
            action.padding(18)
        }
        .animation(.easeOut(duration: 0.4), value: covers)
    }

    private func face(_ base: CGImage?, _ shape: RoundedRectangle) -> some View {
        HStack(spacing: 14) {
            VStack(alignment: .leading, spacing: 10) {
                heading
                hint.font(.footnote).foregroundStyle(.white.opacity(0.8)).lineLimit(2).multilineTextAlignment(.leading)
                Spacer(minLength: FeaturePill.height)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            DailyDeck(covers: Array(covers.prefix(3)), room: covers.isEmpty && isWaiting ? 3 : min(3, covers.count))
        }
        .foregroundStyle(.white)
        .padding(.leading, 18)
        .padding(.trailing, 16)
        .padding(.vertical, 18)
        .frame(maxWidth: .infinity, minHeight: max(least, height ?? 0))
        .background {
            ZStack {
                Color(hex: 0x2A2C38)
                if let base { Image(decorative: base, scale: 1).resizable().interpolation(.high).scaledToFill().transition(.opacity) }
                LinearGradient(colors: [.black.opacity(0.30), .black.opacity(0)], startPoint: .leading, endPoint: .trailing)
            }
        }
        .clipShape(shape)
        .overlay { shape.strokeBorder(.white.opacity(0.12), lineWidth: 0.5) }
        .contentShape(shape)
    }
}

extension EnvironmentValues {
    /// 两张卡片并排时一样高
    @Entry var homeCardHeight: CGFloat?
}

/// 三张封面叠成一摞：最前面的最大，后面两张逐级缩小、压暗，各从右边探出一截
private struct DailyDeck: View {
    let covers: [String]
    /// 留几张封面的位置
    let room: Int
    private static let front: CGFloat = 88, peek: CGFloat = 16

    var body: some View {
        if room > 0 {
            ZStack(alignment: .leading) {
                ForEach(Array(covers.enumerated().reversed()), id: \.offset) { index, cover in
                    let size = Self.front * (1 - 0.14 * CGFloat(index))
                    CoverImage(reference: cover, size: size, cornerRadius: size * 0.16)
                        .overlay { RoundedRectangle(cornerRadius: size * 0.16, style: .continuous).fill(.black.opacity(0.22 * Double(index))) }
                        .overlay { RoundedRectangle(cornerRadius: size * 0.16, style: .continuous).strokeBorder(.white.opacity(0.18), lineWidth: 0.7) }
                        .shadow(color: .black.opacity(0.22), radius: 6, x: 2, y: 3)
                        .offset(x: Self.front + Self.peek * CGFloat(index) - size)
                }
            }
            .frame(width: Self.front + Self.peek * CGFloat(room - 1), height: Self.front, alignment: .leading)
            .accessibilityHidden(true)
        }
    }
}

private struct FeaturePill: View {
    static let height: CGFloat = 38

    let title: LocalizedStringKey
    let symbol: String
    var isBusy = false
    let run: () -> Void
    @Environment(\.isEnabled) private var isEnabled

    var body: some View {
        Button(action: run) {
            HStack(spacing: 7) {
                if isBusy { ProgressView().controlSize(.small).tint(.black) } else { Image(systemName: symbol).font(.system(size: 13, weight: .bold)) }
                Text(title).font(.subheadline.weight(.semibold)).lineLimit(1)
            }
            .foregroundStyle(.black)
            .padding(.leading, 13)
            .padding(.trailing, 16)
            .frame(minHeight: Self.height)
            .background(.white, in: .capsule)
            .contentShape(.capsule.inset(by: -6))
        }
        .buttonStyle(.pressable(0.94))
        .disabled(isBusy)
        .opacity(isEnabled ? 1 : 0.5)
    }
}
