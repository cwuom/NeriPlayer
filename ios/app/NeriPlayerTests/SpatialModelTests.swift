import Foundation
import NeriCore
import Testing
@testable import NeriPlayer

/// 从播放器到界面整个走一遍：播放器、核心、摆法和模型都是真的，耳机是假的。全程静音，不联网
extension SpatialPlacerTests {
    @MainActor struct Whole {
        private final class Room {
            let scratch = Scratch(), suite = "test.spatial.\(UUID())"
            let settings: AppSettings, player: PlayerModel, bridge: PlaybackBridge, spatial: SpatialModel

            init(isInstalled: Bool = true) throws {
                let folder = scratch.folder, wakeup = Wakeup(strain: { false }, heat: { false })
                let core = MusicCore(
                    config: CoreConfig(
                        databasePath: folder.appending(path: "library.db").path, documentsPath: folder.path, downloadsPath: folder.path,
                        syncPath: folder.path, syncCachePath: folder.path, deviceName: "test", mods: .app(support: folder)
                    ),
                    vault: KeychainVault()
                )
                settings = AppSettings(store: try #require(UserDefaults(suiteName: suite)))
                settings.preparing = PrepareSettings(spreadsSound: true, rendersInApp: true)
                let cache = StreamCache(directory: folder.appending(path: "cache"), limitBytes: 1 << 20)
                bridge = PlaybackBridge(cache: cache, controller: core.player, placements: SpatialStore(folder: folder.appending(path: "maps")))
                bridge.setMutedForTesting()
                player = PlayerModel(controller: core.player)
                spatial = SpatialModel(
                    settings: settings, bridge: bridge, player: player, cache: cache, wakeup: wakeup, store: SpatialStore(folder: folder.appending(path: "maps")),
                    installer: try isInstalled ? SpatialShelf.installed() : SpatialShelf.installer()
                )
            }

            func song(_ name: String) -> Song {
                Song(
                    platform: .local, id: name, title: name, artist: "", album: "", durationMs: 8_000, coverUrl: nil, artists: [], albumId: nil,
                    partId: 0, relativePath: "\(name).wav", subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
                )
            }

            func save(_ name: String) throws {
                let made = try SpatialTests.song(in: scratch.folder)
                _ = try FileManager.default.replaceItemAt(scratch.folder.appending(path: "\(name).wav"), withItemAt: made)
            }

            func wear(_ route: EarRoute) { bridge.onEarsChanged?(route) }

            func clear() {
                player.controller.clear()
                spatial.installer.remove()
                UserDefaults().removePersistentDomain(forName: suite)
            }
        }

        private func wait(_ what: Comment, _ location: SourceLocation = #_sourceLocation, until condition: () -> Bool) async throws {
            for _ in 0..<1_000 where !condition() { try await Task.sleep(for: .milliseconds(20)) }
            #expect(condition(), what, sourceLocation: location)
        }

        /// 没戴耳机、两边都不渲染的时候什么都不算，滑块也不能动；戴上就算，算好当场换上，再备好下一首
        @Test func workIsDoneOnlyForWhatIsSpread() async throws {
            let room = try Room(), spatial = room.spatial
            defer { room.clear() }
            for name in ["a", "b"] { try room.save(name) }
            room.player.play([room.song("a"), room.song("b")], at: 0)
            try await wait("放起来") { room.player.isAdvancing }
            try await Task.sleep(for: .milliseconds(500))
            #expect(spatial.parts == .inactive && spatial.store.usedBytes == 0)
            // 戴着的耳机没开系统的空间音频，也没选由应用渲染
            room.settings.preparing.rendersInApp = false
            room.wear(.headphones)
            try await Task.sleep(for: .milliseconds(300))
            #expect(spatial.parts == .inactive && spatial.store.usedBytes == 0)

            room.settings.preparing.rendersInApp = true
            spatial.apply()
            try await wait("算好了") { spatial.parts == .ready }
            let one = spatial.store.usedBytes
            #expect(one > 0 && room.player.song?.id == "a")
            try await wait("下一首也好了") { spatial.store.usedBytes > one }
            room.wear(.none)
            #expect(spatial.parts == .inactive)
        }

        /// 同一首歌换了一份录音：旧的结果不再显示，按新的重新算，旧的那份还留着
        @Test func anotherRecordingStartsOver() async throws {
            let room = try Room(), spatial = room.spatial, song = room.song("a")
            defer { room.clear() }
            try room.save("a")
            room.wear(.headphones)
            room.player.play([song], at: 0)
            try await wait("算好了") { spatial.parts == .ready }
            let first = try #require(room.bridge.sound(of: song)?.recording)
            #expect(spatial.store.contains(first))

            let path = room.scratch.folder.appending(path: "a.wav").path
            try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSince1970: 1_700_000_000)], ofItemAtPath: path)
            room.player.play([song], at: 0)
            try await wait("换成另一份") { room.bridge.sound(of: song).map { $0.recording != first } ?? false }
            let second = try #require(room.bridge.sound(of: song)?.recording)
            #expect(spatial.parts != .ready || spatial.store.contains(second))
            try await wait("按新的再算") { spatial.parts == .ready && spatial.store.contains(second) }
            #expect(spatial.store.contains(first))
        }

        /// 播放器里是同一首歌的另一份录音时，不能拿它的声音算到这一份的名下
        @Test func anotherRecordingIsNotMixedIn() async throws {
            SpatialShelf.manner.withLock { $0 = .silent }
            let room = try Room(isInstalled: false), spatial = room.spatial, song = room.song("a"), folder = room.scratch.folder
            defer { room.clear() }
            // 长一倍，认得出算的是哪一份
            try FileManager.default.moveItem(at: try SpatialTests.song(in: folder, frames: 2 * SpatialTests.frames), to: folder.appending(path: "other.wav"))
            try room.save("a")
            room.wear(.headphones)
            room.player.play([song], at: 0)
            try await wait("等着模型") { spatial.parts == .downloading && room.bridge.sound(of: song) != nil }
            let wanted = try #require(room.bridge.sound(of: song)?.recording)
            let other = ResolvedStream(
                url: folder.appending(path: "other.wav").path, headers: [:], mimeType: nil, fileExtension: "wav", contentLength: 0, bitrateKbps: 0,
                cacheKey: song.key, isLocalFile: true, isKept: false, isPreview: false, quality: nil, levelId: nil, levelName: nil,
                resolvedAtMs: 0, videoId: nil, videoPart: 0, replacement: nil, roomUrl: nil, isLive: false
            )
            room.bridge.load(item: EngineItem(token: 1_000, song: song, stream: other), startMs: 0, autoplay: true)
            try await wait("播放器里换了") { room.bridge.sound(of: song).map { $0.recording != wanted } ?? false }

            spatial.installer.cancel()
            SpatialShelf.manner.withLock { $0 = .gives((try? Data(contentsOf: SpatialTests.network)) ?? Data()) }
            spatial.installer.install()
            try await wait("算好了") { spatial.store.contains(wanted) }
            let facts = try #require(await SpatialMaker.facts(wanted, in: spatial.store))
            #expect(facts.fits(Double(SpatialTests.seconds)) && !facts.fits(Double(SpatialTests.seconds * 2)))
        }

        /// 换一副耳机，看到的和改到的都换成那副的；音箱不算耳机，改的是共用的
        @Test func settingsFollowTheHeadphones() throws {
            let room = try Room(), spatial = room.spatial
            defer { room.clear() }
            room.wear(.none)
            spatial.taste = SpatialTaste(voice: 2)
            room.wear(.bluetooth(id: "pods", isSpatial: true))
            #expect(spatial.taste == SpatialTaste(voice: 2))
            spatial.taste.high = -3
            room.wear(.headphones)
            #expect(spatial.taste == SpatialTaste(voice: 2))
            spatial.taste = SpatialTaste()
            room.wear(.bluetooth(id: "car", isSpatial: false))
            spatial.taste.low = 1
            #expect(room.settings.preparing.taste == SpatialTaste(voice: 2, low: 1))
            room.wear(.bluetooth(id: "pods", isSpatial: true))
            #expect(spatial.taste == SpatialTaste(voice: 2, high: -3) && room.settings.preparing.ownTastes["wired"] == SpatialTaste())
        }

        /// 打开开关就下载，没下完又关掉就停下
        @Test func turningItOffStopsTheDownload() async throws {
            SpatialShelf.manner.withLock { $0 = .silent }
            let room = try Room(isInstalled: false), spatial = room.spatial
            defer { room.clear() }
            spatial.switched()
            #expect(spatial.installer.state.isBusy && spatial.parts == .downloading)
            room.settings.preparing.spreadsSound = false
            spatial.switched()
            #expect(spatial.installer.state == .none && spatial.parts == .inactive)
        }
    }
}
