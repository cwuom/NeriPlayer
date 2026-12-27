import Foundation
import NeriCore
import Observation
import Synchronization
import Testing
@testable import NeriPlayer

/// 系统送来的下载结果会晚到一会儿，取消之前的不能算到后来重新下载的头上
@MainActor
@Suite(.serialized)
struct DownloadTests {
    private let app = AppModel.shared
    private var downloads: DownloadManager { app.downloads }

    private func song(_ id: String) -> Song {
        Song(
            platform: .netease, id: id, title: "Song \(id)", artist: "", album: "", durationMs: 1000, coverUrl: nil, artists: [], albumId: nil,
            partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
        )
    }

    private final class Transfers: DownloadTransport {
        var onEvent: ((DownloadTransfer.Event) -> Void)?
        var requests: [(job: DownloadJob, overCellular: Bool)] = []
        var cancelled: [String] = []
        var restored: [(job: DownloadJob, overCellular: Bool)] = []
        var encodings = 0
        var resolving: ((Song) -> Void)?

        func start(_ request: URLRequest, job: DownloadJob) {
            requests.append((job, request.allowsCellularAccess))
        }
        func cancel(_ key: String) { cancelled.append(key) }
        func reconnect() async -> [(job: DownloadJob, overCellular: Bool)] { restored }

        func waitForRequests(_ count: Int) async {
            for _ in 0..<100 where requests.count < count { await Task.yield() }
        }
    }

    private let scratch = Scratch()

    private func manager(_ transfers: Transfers, settings: AppSettings) async -> DownloadManager {
        let core = app.core
        let manager = DownloadManager(
            core: core, settings: settings, cache: app.cache, transfer: transfers, pendingFile: scratch.folder.appending(path: "queue.json"),
            encode: { song in
                transfers.encodings += 1
                return core.encodeSong(song: song)
            },
            resolve: { song, _ in
                transfers.resolving?(song)
                return ResolvedStream(
                    url: "https://example.invalid/song.mp3", headers: [:], mimeType: nil, fileExtension: "mp3", contentLength: 0, bitrateKbps: 0,
                    cacheKey: UUID().uuidString, isLocalFile: false, isKept: false, isPreview: false, quality: nil, levelId: nil, levelName: nil,
                    resolvedAtMs: 0, videoId: nil, videoPart: 0, replacement: nil, roomUrl: nil, isLive: false
                )
            }
        )
        manager.networkChanged(online: false, cellular: false)
        await manager.restore()
        return manager
    }

    @Test func cellularPermissionChangesDuringResolutionAndTransfer() async throws {
        let name = "test.downloads.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let settings = AppSettings(store: store), transfers = Transfers()
        settings.download.overCellular = true
        let manager = await manager(transfers, settings: settings)
        let manual = song("9100000001"), automatic = song("9100000002"), resolving = song("9100000003")
        manager.networkChanged(online: true, cellular: false)
        manager.add([manual])
        manager.add([automatic], wifiOnly: true)
        await transfers.waitForRequests(2)
        let first = try #require(transfers.requests.first { $0.job.key == manual.key })
        #expect(first.overCellular)
        #expect(transfers.requests.first { $0.job.key == automatic.key }?.overCellular == false)

        transfers.resolving = { [weak manager] song in
            guard song.key == resolving.key else { return }
            settings.download.overCellular = false
            manager?.cellularAllowanceChanged()
        }
        manager.add([resolving])
        await transfers.waitForRequests(4)
        #expect(transfers.cancelled == [manual.key])
        #expect(transfers.requests.count == 4)
        #expect(transfers.requests.suffix(2).allSatisfy { !$0.overCellular })
        manager.networkChanged(online: true, cellular: true)
        manager.handle(.failed(first.job, .storage))
        #expect(manager.state(of: manual) == .running(0))
        let replacement = try #require(transfers.requests.last { $0.job.key == manual.key })
        #expect(replacement.job.attempt != first.job.attempt)
        manager.handle(.interrupted(replacement.job))
        #expect(manager.state(of: manual) == .waiting)
        manager.networkChanged(online: true, cellular: false)
        await transfers.waitForRequests(5)
        #expect(transfers.requests.count == 5 && transfers.requests.last?.overCellular == false)

        let withdrawn = transfers.cancelled
        settings.download.overCellular = true
        manager.cellularAllowanceChanged()
        #expect(transfers.cancelled == withdrawn, "还连着 Wi-Fi，放开流量不该让正在下的重来")
        manager.networkChanged(online: true, cellular: true)
        await transfers.waitForRequests(7)
        #expect(Set(transfers.cancelled.dropFirst(withdrawn.count)) == [manual.key, resolving.key])
        #expect(transfers.requests.suffix(2).allSatisfy(\.overCellular))
        #expect(transfers.encodings == 3)
        manager.cancelAll()
    }

    @Test func aRestoredRequestCannotKeepAnOldAllowance() async throws {
        let name = "test.downloads.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let transfers = Transfers(), settings = AppSettings(store: store)
        let track = song("9100000004")
        let queue = await manager(transfers, settings: settings)
        queue.add([track])
        let old = DownloadJob(key: track.key, song: app.core.encodeSong(song: track), fileName: "old.mp3", attempt: nil)
        transfers.restored = [(old, true)]
        let restored = await manager(transfers, settings: settings)
        #expect(transfers.cancelled == [track.key])
        restored.networkChanged(online: true, cellular: true)
        #expect(restored.state(of: track) == .waiting)
        restored.networkChanged(online: true, cellular: false)
        await transfers.waitForRequests(1)
        #expect(transfers.requests.first?.overCellular == false)
        restored.handle(.failed(old, .unavailable))
        #expect(restored.state(of: track) == .running(0))
        restored.cancelAll()
    }

    @Test func queuedSongsAreEncodedOnceAcrossSavesAndRestarts() async throws {
        let name = "test.downloads.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let transfers = Transfers(), settings = AppSettings(store: store)
        let queue = await manager(transfers, settings: settings)
        let songs = (0..<1000).map { song(String(9200000000 + $0)) }
        queue.add(songs, wifiOnly: true)
        #expect(transfers.encodings == 1000)
        queue.add([songs[0]])
        queue.cancel(Set(songs.dropFirst(2).map(\.key)))
        #expect(transfers.encodings == 1000)
        let restored = await manager(transfers, settings: settings)
        #expect(restored.pending.map(\.id) == [songs[0].key, songs[1].key])
        #expect(restored.pending.map(\.wifiOnly) == [false, true])
        restored.networkChanged(online: true, cellular: false)
        await transfers.waitForRequests(2)
        let failed = try #require(transfers.requests.first { $0.job.key == songs[1].key })
        restored.handle(.failed(failed.job, .unavailable))
        restored.cancel([songs[0].key])
        let again = await manager(transfers, settings: settings)
        #expect(again.pending.map(\.id) == [songs[1].key])
        #expect(again.state(of: songs[1]) == .failed(.unavailable))
        #expect(transfers.encodings == 1000)
    }

    @Test func progressDoesNotInvalidateTheDownloadedList() async throws {
        let name = "test.downloads.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let transfers = Transfers(), settings = AppSettings(store: store)
        settings.download.parallel = 6
        let queue = await manager(transfers, settings: settings)
        let songs = (0..<6).map { song(String(9300000000 + $0)) }
        #expect(!queue.hasPending)
        queue.add(songs)
        queue.networkChanged(online: true, cellular: false)
        await transfers.waitForRequests(6)
        #expect(transfers.requests.count == 6)
        var reads = 0
        let files = DownloadedTracks((0..<5000).lazy.map { index in
            reads += 1
            return DownloadRecord(song: self.song(String(index)), fileName: "\(index).mp3", sizeBytes: 100, mimeType: nil, quality: nil)
        })
        let changes = Mutex(0)
        let busy = withObservationTracking { queue.hasPending } onChange: { changes.withLock { $0 += 1 } }
        #expect(busy)
        for step in 1...50 {
            for request in transfers.requests {
                queue.handle(.progress(request.job, Double(step) / 50))
                #expect(files.songs.count == 5000 && !files.summary.isEmpty)
            }
        }
        #expect(reads == 5000)
        #expect(changes.withLock { $0 } == 0)
        #expect(queue.progress == 1)
        let first = try #require(transfers.requests.first)
        queue.handle(.failed(first.job, .storage))
        queue.cancel(Set(songs.map(\.key)).subtracting([first.job.key]))
        #expect(queue.hasPending)
        queue.clearFailed()
        #expect(!queue.hasPending)
        #expect(changes.withLock { $0 } == 1)
    }

    /// 断着网排队，什么都不会真的去下
    private func queued(_ song: Song) async {
        await app.start()
        while !downloads.isRestored { try? await Task.sleep(for: .milliseconds(10)) }
        downloads.networkChanged(online: false, cellular: false)
        downloads.cancel([song.key])
        // 上次没通过时可能留下了记录
        _ = await downloads.delete([song])
        downloads.add([song])
    }

    private func job(_ song: Song, attempt: UUID? = UUID()) throws -> (job: DownloadJob, file: URL) {
        let name = "test-\(UUID().uuidString).mp3", file = DownloadManager.folder.appending(path: name)
        try Data(repeating: 1, count: 64).write(to: file)
        return (DownloadJob(key: song.key, song: app.core.encodeSong(song: song), fileName: name, attempt: attempt), file)
    }

    @Test func aLateResultDoesNotFinishTheNextAttempt() async throws {
        let song = song("9000000001")
        await queued(song)
        let (job, file) = try job(song)
        downloads.handle(.finished(job, 64))
        for _ in 0..<100 where FileManager.default.fileExists(atPath: file.path) { try await Task.sleep(for: .milliseconds(20)) }
        #expect(!FileManager.default.fileExists(atPath: file.path), "没人要的文件不能留在下载文件夹里")
        #expect(downloads.state(of: song) == .waiting)
        #expect(!downloads.isDownloaded(song))
        #expect(try await app.core.downloads().allSatisfy { $0.song.key != song.key })
        downloads.cancel([song.key])
    }

    @Test func otherLateMessagesAreIgnoredToo() async throws {
        let song = song("9000000002")
        await queued(song)
        let late = DownloadJob(key: song.key, song: app.core.encodeSong(song: song), fileName: "late.mp3", attempt: UUID())
        for event in [DownloadTransfer.Event.progress(late, 0.5), .failed(late, .storage), .refused(late), .refused(late), .interrupted(late)] {
            downloads.handle(event)
            #expect(downloads.state(of: song) == .waiting)
        }
        downloads.cancel([song.key])
    }

    /// 编号跟着任务交给系统，重启以后还认得；旧版本交出去的没有编号，也读得出来
    @Test func theAttemptIsKeptWithTheTask() throws {
        let job = DownloadJob(key: "k", song: "s", fileName: "a.mp3", attempt: UUID())
        #expect(try JSONDecoder().decode(DownloadJob.self, from: JSONEncoder().encode(job)).attempt == job.attempt)
        #expect(try JSONDecoder().decode(DownloadJob.self, from: Data(#"{"key":"k","song":"s","fileName":"a.mp3"}"#.utf8)).attempt == nil)
    }
}
