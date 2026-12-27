import Foundation
import NeriCore
import Testing
@testable import NeriPlayer

@MainActor
struct HomeTests {
    private let song = Song(
        platform: .youtube, id: "1", title: "Song", artist: "", album: "", durationMs: 1000, coverUrl: nil, artists: [], albumId: nil,
        partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
    )

    private func shelf(_ songs: [Song]) -> Shelf { Shelf(id: .youtubePicks, collections: [], songs: songs, notes: [:]) }

    /// 上次什么也没有的那一排，下次打开时不占位置；有了内容就回来
    @Test func emptyShelvesTakeNoRoomNextTime() throws {
        let name = "test.home.\(UUID())", defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let first = HomeModel(defaults: defaults)
        #expect(!first.isBlank(.youtubePicks))
        first.take(shelf([]), as: .youtubePicks)
        #expect(first.isBlank(.youtubePicks) && !first.isBlank(.charts))

        let second = HomeModel(defaults: defaults)
        #expect(second.isBlank(.youtubePicks))
        #expect(second.take(shelf([song]), as: .youtubePicks))
        #expect(!second.isBlank(.youtubePicks) && second.state(.youtubePicks).value?.songs.count == 1)
        #expect(!HomeModel(defaults: defaults).isBlank(.youtubePicks))
    }

    /// 内容没变时不重画
    @Test func theSameShelfChangesNothing() throws {
        let name = "test.home.\(UUID())", defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let model = HomeModel(defaults: defaults)
        #expect(model.take(shelf([song]), as: .youtubePicks))
        #expect(!model.take(shelf([song]), as: .youtubePicks))
    }
}
