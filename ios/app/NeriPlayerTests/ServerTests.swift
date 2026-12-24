import NeriCore
import Testing
@testable import NeriPlayer

/// 音乐服务器的内容认得出是哪台服务器的，电台不当成普通的歌
@MainActor
struct ServerTests {
    private static let home = "0b0e1d4c-3f0a-4c1e-9d2b-7a6f5e4d3c2b"

    private func song(_ platform: Platform, _ id: String) -> Song {
        Song(
            platform: platform, id: id, title: "歌", artist: "", album: "", durationMs: 0, coverUrl: nil, artists: [], albumId: nil,
            partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
        )
    }

    @Test func songsAndStationsKnowTheirServer() {
        let plain = song(.subsonic, "\(Self.home)/so1"), station = song(.subsonic, "radio:\(Self.home)/st1")
        #expect(plain.serverId == Self.home && station.serverId == Self.home)
        #expect(!plain.isStation && plain.canDownload)
        #expect(station.isStation && !station.canDownload)
        #expect(song(.netease, "1").serverId == nil)
    }

    @Test func collectionsKnowTheirServer() {
        let album = CollectionRef.make(platform: .subsonic, kind: .album, id: "\(Self.home)/al1", title: "专辑", coverUrl: nil)
        #expect(album.serverId == Self.home && !album.canSave)
        #expect(CollectionRef.make(platform: .netease, kind: .album, id: "1", title: "", coverUrl: nil).serverId.isEmpty)
    }

    /// 模组一次要动几个平台时，问题里把它们都写出来
    @Test func severalPlatformsAreAllNamed() {
        #expect(modPlatformName("server") == String(localized: Platform.subsonic.displayName))
        let both = modPlatformName("netease/server")
        #expect(both.contains(String(localized: Platform.netease.displayName)) && both.contains(String(localized: Platform.subsonic.displayName)))
        #expect(modPlatformName("elsewhere") == "elsewhere")
    }
}
