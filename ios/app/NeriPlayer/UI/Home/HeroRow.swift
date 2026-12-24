import NeriCore
import SwiftUI

/// 首页最上面横向滑动的大卡片
struct HeroRow: View {
    let mine: OwnHome.Mine
    let model: HomeModel
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @Environment(\.onAccent) private var onAccent
    @State private var showsLogin = false

    var body: some View {
        Rail(spacing: 14) {
            if let song = app.player.song {
                HeroCard(
                    eyebrow: "接着听", title: song.title, subtitle: song.artist, covers: [song.coverUrl].compactMap { $0 },
                    isPlaying: app.player.isPlaying, open: { router.showsPlayer = true }, play: { app.player.togglePlay() }
                )
            }
            if let favorites = mine.favorites, favorites.songCount >= 5 {
                HeroCard(
                    eyebrow: "随机听", title: favorites.displayName, subtitle: String(localized: "\(favorites.songCount) 首"), covers: favorites.covers,
                    symbol: "heart.fill", open: { router.open(.playlist(id: favorites.id, name: favorites.displayName)) },
                    play: { app.perform { app.player.shuffle(try await app.core.playlistSongs(id: favorites.id), playlist: favorites.id) } }
                )
            }
            if mine.frequent.count >= 5 {
                let songs = mine.frequent.map(\.song)
                HeroCard(
                    eyebrow: "最近一个月", title: String(localized: "常听的歌"), subtitle: String(localized: "\(songs.count) 首"),
                    covers: distinctCovers(songs), symbol: "chart.bar.fill", open: { router.open(.listening) }, play: { app.player.play(songs) }
                )
            }
            if app.accounts.netease == nil { signIn }
            ForEach(picks, id: \.key) { pick in
                HeroCard(
                    eyebrow: pick.kind == .chart ? "正在流行" : "推荐歌单", title: pick.title, subtitle: pick.highlights.first ?? pick.subtitle,
                    covers: [pick.coverUrl].compactMap { $0 }, open: { router.open(.collection(pick)) },
                    play: { app.perform { app.player.play(try await app.core.catalog.detail(ref: pick).songs) } }
                )
            }
        }
        .sheet(isPresented: $showsLogin) { SignInSheet(site: .netease) }
    }

    /// 刚装好还没有自己的内容，用榜单和推荐歌单把这一排补满
    private var picks: [CollectionRef] {
        let own = (app.player.hasSong ? 1 : 0) + ((mine.favorites?.songCount ?? 0) >= 5 ? 1 : 0) + (mine.frequent.count >= 5 ? 1 : 0)
        let charts = model.state(.charts).value?.collections.filter { !$0.highlights.isEmpty }.suffix(1) ?? []
        let lists = model.state(.recommendedPlaylists).value?.collections.prefix(max(1, 3 - own)) ?? []
        return Array(charts) + Array(lists)
    }

    private var signIn: some View {
        Button { showsLogin = true } label: {
            VStack(alignment: .leading, spacing: 8) {
                HeroEyebrow("还没登录")
                VStack(spacing: 0) {
                    Image(systemName: "person.crop.circle.badge.plus")
                        .font(.system(size: 76, weight: .regular))
                        .frame(width: HeroCard.width, height: HeroCard.width)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("登录网易云音乐").font(.headline)
                        Text("查看每日推荐和你的歌单").font(.subheadline).opacity(0.75)
                    }
                    .lineLimit(1)
                    .padding(.horizontal, 16)
                    .frame(width: HeroCard.width, height: HeroCard.height - HeroCard.width, alignment: .leading)
                    .background(.black.opacity(0.16), in: .rect)
                }
                .foregroundStyle(onAccent)
                .background(.tint, in: .rect(cornerRadius: 18, style: .continuous))
                .clipShape(.rect(cornerRadius: 18, style: .continuous))
            }
            .contentShape(.rect)
        }
        .buttonStyle(.pressable(0.97))
    }
}

private struct HeroEyebrow: View {
    private let text: LocalizedStringKey
    init(_ text: LocalizedStringKey) { self.text = text }

    var body: some View {
        Text(text).font(.footnote.weight(.semibold)).foregroundStyle(.secondary)
    }
}

/// 上面是封面，下面一条同色的底，放标题和播放键
private struct HeroCard: View {
    static let width: CGFloat = 248
    static let height: CGFloat = 248 + 76

    let eyebrow: LocalizedStringKey
    let title: String
    let subtitle: String
    let covers: [String]
    var symbol = "music.note"
    var isPlaying = false
    let open: () -> Void
    let play: () -> Void

    @State private var colors = Fetched<Palette>()

    private var palette: Palette? {
        colors.value(for: covers.first) { cover in
            guard let image = await ImagePipeline.shared.image(cover, pixels: 160) else { return nil }
            return await Palette.extract(from: image)
        }
    }

    var body: some View {
        let palette = palette
        return VStack(alignment: .leading, spacing: 8) {
            HeroEyebrow(eyebrow)
            ZStack(alignment: .bottomTrailing) {
                Button(action: open) {
                    VStack(spacing: 0) {
                        MosaicCover(covers: covers, size: Self.width, cornerRadius: 0, symbol: symbol)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(title).font(.headline)
                            Text(subtitle).font(.subheadline).foregroundStyle(.white.opacity(0.75))
                        }
                        .lineLimit(1)
                        .padding(.leading, 16)
                        .padding(.trailing, 68)
                        .frame(width: Self.width, height: Self.height - Self.width, alignment: .leading)
                    }
                    .foregroundStyle(.white)
                    .background((palette ?? .neutral).deep)
                    .clipShape(.rect(cornerRadius: 18, style: .continuous))
                    .contentShape(.rect(cornerRadius: 18, style: .continuous))
                }
                .buttonStyle(.pressable(0.97))
                .accessibilityLabel(Text("\(title)，\(subtitle)"))
                Button(action: play) {
                    Image(systemName: isPlaying ? "pause.fill" : "play.fill")
                        .font(.system(size: 17, weight: .bold))
                        .contentTransition(.symbolEffect(.replace.downUp))
                        .foregroundStyle((palette ?? .neutral).deep)
                        .frame(width: 42, height: 42)
                        .background(.white, in: .circle)
                        .contentShape(.circle.inset(by: -6))
                }
                .buttonStyle(.pressable(0.86))
                .padding(.trailing, 15)
                .padding(.bottom, 17)
                .haptic(.impact(weight: .light), trigger: isPlaying)
                .accessibilityLabel(isPlaying ? "暂停" : "播放")
            }
        }
        .frame(width: Self.width)
        .animation(.smooth(duration: 0.5), value: palette)
    }
}
