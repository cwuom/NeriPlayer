import Foundation
import NeriCore
import Testing
@testable import NeriPlayer

@MainActor struct HeartTests {
    private let scratch = Scratch()

    private func song(_ id: String, artist: String, album: String) -> Song {
        Song(
            platform: .netease, id: id, title: "歌 \(id)", artist: artist, album: album, durationMs: 1_000, coverUrl: nil, artists: [], albumId: nil,
            partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
        )
    }

    private struct Refused: Error {}

    /// 撤销导入要等账号换回来，等多久红心都不能趁这时候先对上
    @Test func heartsAreNotSyncedWhileAnImportIsUndone() async throws {
        var ends = 0, starts = 0
        func waitForEnd(_ count: Int) async throws { for _ in 0..<200 where ends < count { try await Task.sleep(for: .milliseconds(20)) } }
        let hold = LikesHold(wait: .milliseconds(100)) { starts += 1 } onEnd: { ends += 1 }
        #expect(!hold.isOn)
        hold.start()
        try await hold.during {
            try await Task.sleep(for: .milliseconds(400))
            #expect(hold.isOn && ends == 0)
        }
        #expect(hold.isOn && ends == 0, "做完以后还要再等一会儿")
        try await waitForEnd(1)
        #expect(!hold.isOn && ends == 1 && starts == 1)
        // 没做成的也一样，不能从此再也不对了
        await #expect(throws: Refused.self) { try await hold.during { throw Refused() } }
        #expect(hold.isOn)
        try await waitForEnd(2)
        #expect(!hold.isOn && ends == 2 && starts == 2)
    }

    /// 账号只换回来一半就去对，会对到不该对的人那里
    @Test func nothingIsSyncedUntilEveryAccountIsBack() async throws {
        var ends = 0, starts = 0
        let hold = LikesHold(wait: .milliseconds(50)) { starts += 1 } onEnd: { ends += 1 }
        await #expect(throws: Refused.self) { try await hold.takeBack(["别人"], signedIn: { ["别人"] }) { throw Refused() } }
        try await Task.sleep(for: .milliseconds(400))
        #expect(hold.isOn && ends == 0)
        try await hold.takeBack(["别人"], signedIn: { ["自己"] }) {}
        for _ in 0..<100 where ends == 0 { try await Task.sleep(for: .milliseconds(20)) }
        #expect(!hold.isOn && ends == 1 && starts == 1)
    }

    /// 没换回来的账号还登录着，重启也不能照着它去对；把它退出就放开，不能从此再也不同步
    @Test func anUnfinishedUndoOutlivesARestart() async throws {
        let name = "test.hold.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        var ends = 0, starts = 0
        func opened() -> LikesHold { LikesHold(wait: .milliseconds(20), store: store) { starts += 1 } onEnd: { ends += 1 } }
        func waitForEnd() async throws { for _ in 0..<100 where ends == 0 { try await Task.sleep(for: .milliseconds(20)) } }
        // 换到一半应用就没了，也已经记下
        await #expect(throws: Refused.self) {
            try await opened().takeBack(["甲", "乙"], signedIn: { ["甲", "乙", "自己"] }) {
                #expect(opened().isStuck)
                throw Refused()
            }
        }
        try await Task.sleep(for: .milliseconds(200))
        #expect(ends == 0)
        starts = 0
        let hold = opened()
        hold.resume()
        #expect(hold.isOn && hold.isStuck && starts == 1)
        hold.settle(with: ["甲", "乙", "自己"])
        hold.settle(with: ["乙", "自己"])
        #expect(hold.isStuck && ends == 0, "还有一个没退出")
        hold.settle(with: ["自己"])
        try await waitForEnd()
        #expect(!hold.isOn && ends == 1)
        // 退出过又自己登录上的，不再算
        hold.settle(with: ["甲", "乙", "自己"])
        #expect(!hold.isOn && !opened().isStuck)
    }

    /// 又导入了一个文件，里面没有的那个还是别人的；撤销这次导入，原先没换回去的也一起回来
    @Test func anotherImportOnlyReleasesWhatItBrings() async throws {
        let hold = LikesHold(wait: .milliseconds(20)) {}
        await #expect(throws: Refused.self) { try await hold.takeBack(["甲", "乙", "丙"], signedIn: { ["甲", "乙", "丙"] }) { throw Refused() } }
        let earlier = hold.strangers
        hold.release(["乙", "新来的"], signedIn: ["甲", "乙", "新来的"])
        #expect(hold.strangers == ["甲"], "丙已经被换掉了")
        hold.release(["甲"], signedIn: ["甲", "乙"])
        #expect(!hold.isStuck)
        try await hold.takeBack(["新来的"], earlier: earlier, signedIn: { ["甲", "乙"] }) {}
        #expect(hold.strangers == ["甲", "乙"])
    }

    /// 撤销第二次导入时，第一次没换回去的账号会先回来。这时应用被关掉，重启以后也要接着停
    @Test func anEarlierAccountIsNotedBeforeItComesBack() async throws {
        let name = "test.hold.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let hold = LikesHold(wait: .milliseconds(20), store: store) {}
        var signedIn: Set<String> = ["第二个"]
        try await hold.takeBack(["第二个"], earlier: ["第一个"], signedIn: { signedIn }) {
            // 换的过程里账号有一阵子不在，登录状态一变就会来问
            signedIn = []
            hold.settle(with: signedIn)
            signedIn = ["第一个"]
            let reopened = LikesHold(store: store) {}
            reopened.settle(with: signedIn)
            #expect(reopened.isStuck, "第一个已经登录着，重启以后也不能照着它去对")
        }
        #expect(hold.strangers == ["第一个"])
        // 没换成、又已经退出了的不用再等
        await #expect(throws: Refused.self) {
            try await hold.takeBack(["第三个"], earlier: ["第一个"], signedIn: { ["第三个"] }) { throw Refused() }
        }
        #expect(hold.strangers == ["第三个"])
    }

    /// 自己点的同步不等“撤销”过去，但要等账号换完
    @Test func aSyncTheUserAsksForWaitsUntilTheAccountsAreSettled() async throws {
        let hold = LikesHold(wait: .seconds(60)) {}
        var isDone = false
        let change = Task {
            try await hold.during {
                try await Task.sleep(for: .milliseconds(200))
                isDone = true
            }
        }
        for _ in 0..<100 where !hold.isOn { await Task.yield() }
        await hold.settled()
        #expect(isDone && hold.isOn)
        try await change.value
        await hold.settled()
    }

    /// 界面靠收到的名单决定亮不亮，单集和普通歌曲都要点得亮、灭得掉
    @Test func tappedHeartsReachTheApp() async throws {
        let folder = scratch.folder
        let core = MusicCore(
            config: CoreConfig(
                databasePath: folder.appending(path: "library.db").path, documentsPath: folder.path, downloadsPath: folder.path,
                syncPath: folder.path, syncCachePath: folder.path, deviceName: "test", mods: .app(support: folder)
            ),
            vault: KeychainVault()
        )
        var hearts: Hearts?
        let watching = core.observeFavorites { shown in MainActor.assumeIsolated { hearts = shown } }
        defer { watching.cancel() }
        func waitFor(_ song: Song, isLit: Bool) async throws -> Bool {
            for _ in 0..<200 where hearts?.contains(song: song) != isLit { try await Task.sleep(for: .milliseconds(20)) }
            return hearts?.contains(song: song) == isLit
        }
        for song in [song("1", artist: "歌手", album: "专辑"), song("2", artist: "夜航电台", album: "夜航电台")] {
            try await core.setFavorite(song: song, favorite: true)
            #expect(try await waitFor(song, isLit: true))
            #expect(try await core.localFavoriteKeys().contains(song.key))
            try await core.setFavorite(song: song, favorite: false)
            #expect(try await waitFor(song, isLit: false))
        }
    }
}
