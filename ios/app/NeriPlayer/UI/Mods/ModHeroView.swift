import NeriCore
import SwiftUI

/// 页面最上面的大图。没有大图时把封面虚化了铺在后面，都没有就用主题色
struct ModHeroView: View {
    let part: ModPart.Hero
    let model: ModPageModel
    let width: CGFloat
    @Environment(AppModel.self) private var app
    @Environment(\.pageInset) private var inset
    @State private var isExpanded = false

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            banner
            if !part.buttons.isEmpty { FlowLayout(spacing: 10) { ForEach(Array(part.buttons.enumerated()), id: \.offset) { _, key in ModKeyButton(key: key, model: model) } } }
            if !part.description_.isEmpty {
                Text(verbatim: part.description_).font(.subheadline).foregroundStyle(.secondary).lineLimit(isExpanded ? nil : 3)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(.rect)
                    .onTapGesture { withAnimation(Motion.gentle) { isExpanded.toggle() } }
                    .accessibilityAddTraits(.isButton)
            }
        }
        .padding(.horizontal, inset)
    }

    private var banner: some View {
        let hasPicture = part.cover != nil || part.backdrop != nil, size = CGSize(width: max(0, width - inset * 2), height: hasPicture ? 300 : 180)
        return HStack(alignment: .bottom, spacing: 16) {
            face
            VStack(alignment: .leading, spacing: 5) {
                Text(verbatim: part.title).font(.title.weight(.bold)).lineLimit(3).minimumScaleFactor(0.7).accessibilityAddTraits(.isHeader)
                if !part.detail.isEmpty { Text(verbatim: part.detail).font(.subheadline).opacity(0.86).lineLimit(2) }
                if !part.facts.isEmpty { Text(verbatim: part.facts.joined(separator: " · ")).font(.footnote.weight(.medium)).opacity(0.78).lineLimit(2) }
            }
            Spacer(minLength: 0)
        }
        .foregroundStyle(.white)
        .padding(20)
        .frame(width: size.width, height: size.height, alignment: .bottomLeading)
        .background { backdrop(size) }
        .clipShape(.rect(cornerRadius: 26, style: .continuous))
    }

    @ViewBuilder
    private var face: some View {
        let wide = part.shape == .wide, size = CGSize(width: wide ? 132 : 96, height: wide ? 132 * 9 / 16 : 96), radius: CGFloat = part.shape == .round ? 48 : 14
        if let cover = part.cover {
            WebPicture(reference: cover, size: size, cornerRadius: radius, symbol: "music.note").background(.white.opacity(0.14), in: .rect(cornerRadius: radius)).shadow(color: .black.opacity(0.3), radius: 14, y: 6)
        } else if let art = ModArt(part.shapes) {
            ModGlyph(art: art, size: 40).frame(width: 72, height: 72).background(.white.opacity(0.16), in: .rect(cornerRadius: 20, style: .continuous))
        }
    }

    private func backdrop(_ size: CGSize) -> some View {
        ZStack {
            LinearGradient(colors: [app.accentColor.mix(with: .black, by: 0.18), ModPalette.turned(app.accentColor).mix(with: .black, by: 0.4)], startPoint: .topLeading, endPoint: .bottomTrailing)
            if let own = part.backdrop {
                WebPicture(reference: own, size: size)
            } else if let cover = part.cover {
                WebPicture(reference: cover, size: size).scaleEffect(1.3).blur(radius: 28)
            }
            // 白字压在任何图上都看得清
            LinearGradient(stops: [.init(color: .black.opacity(0.08), location: 0), .init(color: .black.opacity(0.16), location: 0.45), .init(color: .black.opacity(0.62), location: 1)], startPoint: .top, endPoint: .bottom)
        }
    }
}
