import NeriCore
import SwiftUI
import UniformTypeIdentifiers

/// 围绕一首歌弹出的几种面板
struct SongSheetRequest: Identifiable {
    enum Kind: Hashable { case comments, encyclopedia, info, edit, insight, lyrics, lyricSearch, lyricShare(line: Int?), lyricCard(LyricCardContent) }

    let kind: Kind
    let song: Song
    var id: String { "\(kind)|\(song.key)" }
}

struct SongSheet: View {
    let request: SongSheetRequest

    var body: some View {
        switch request.kind {
        case .comments: CommentsSheet(song: request.song)
        case .encyclopedia: EncyclopediaSheet(song: request.song)
        case .info: SongInfoSheet(song: request.song)
        case .edit: EditSongSheet(song: request.song)
        case .insight: InsightSheet(song: request.song)
        case .lyrics: LyricSheet(song: request.song)
        case .lyricSearch: LyricSheet(song: request.song, searches: true)
        case .lyricShare(let line): ShareLyricsSheet(song: request.song, firstLine: line)
        case .lyricCard(let content): LyricCardSheet(song: request.song, content: content)
        }
    }
}

/// 面板顶上的封面、歌名和歌手
struct SongHeading: View {
    let song: Song
    var size: CGFloat = 58

    var body: some View {
        HStack(spacing: 14) {
            CoverImage(reference: song.coverUrl, size: size, cornerRadius: 9)
            VStack(alignment: .leading, spacing: 3) {
                Text(song.title).font(.headline)
                if !song.artist.isEmpty { Text(song.artist).font(.subheadline).foregroundStyle(.secondary) }
            }
            .lineLimit(1)
        }
        .accessibilityElement(children: .combine)
    }
}

func copyText(_ text: String, app: AppModel) {
    UIPasteboard.general.string = text
    app.show("已复制", symbol: "doc.on.doc")
}

/// 带着令牌或密钥的文字，十分钟后从剪贴板里消失
func copySecret(_ text: String, app: AppModel, told: LocalizedStringResource = "已复制") {
    UIPasteboard.general.setItems([[UTType.plainText.identifier: text]], options: [.expirationDate: Date.now.addingTimeInterval(600)])
    app.show(told, symbol: "doc.on.doc")
}
