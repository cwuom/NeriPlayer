import NeriCore
import SwiftUI

/// 分享一首歌的链接。有模组要改附带的文字时先问过它，没有时直接用系统的分享
struct SongShareLink<Face: View>: View {
    let song: Song
    let url: URL
    @ViewBuilder let face: () -> Face
    @Environment(AppModel.self) private var app

    var body: some View {
        if app.mods.core.changesSharedText {
            Button { app.mods.share(song, url: url) } label: { face() }
        } else {
            ShareLink(item: url, message: Text(verbatim: "\(song.title) - \(song.artist)")) { face() }
        }
    }
}
