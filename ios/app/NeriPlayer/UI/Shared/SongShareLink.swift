import NeriCore
import SwiftUI

/// 分享一首歌的链接。要先问过模组的，点了以后才准备文字；其余的直接用系统的分享
struct SongShareLink<Face: View>: View {
    let song: Song
    @ViewBuilder let face: () -> Face
    @Environment(AppModel.self) private var app

    var body: some View {
        if let url = song.shareURL, !app.mods.core.changesSharedText {
            ShareLink(item: url, message: Text(verbatim: "\(song.title) - \(song.artist)")) { face() }
        } else {
            Button { app.mods.share(song) } label: { face() }
        }
    }
}
