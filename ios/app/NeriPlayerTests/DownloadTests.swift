import AVFoundation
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

    final class Transfers: DownloadTransport {
        var onEvent: ((DownloadTransfer.Event) -> Void)?
        var requests: [(job: DownloadJob, overCellular: Bool, overExpensive: Bool)] = []
        var cancelled: [String] = []
        var preserving: [String] = []
        var modKeys: Set<String> = []
        var restored: [(job: DownloadJob, overCellular: Bool?)] = []
        var encodings = 0
        var resolving: ((Song) -> Void)?

        func start(_ request: URLRequest, job: DownloadJob) {
            requests.append((job, request.allowsCellularAccess, request.allowsExpensiveNetworkAccess))
        }
        func cancel(_ key: String, preservingProgress: Bool) {
            cancelled.append(key)
            if preservingProgress { preserving.append(key) }
        }
        func reconnect() async -> [(job: DownloadJob, overCellular: Bool?)] { restored }

        func waitForRequests(_ count: Int) async {
            for _ in 0..<100 where requests.count < count { await Task.yield() }
        }
    }

    private let scratch = Scratch()

    private final class Room { var isSpare = true }

    private func manager(_ transfers: Transfers, settings: AppSettings, room: Room = Room()) async -> DownloadManager {
        let core = app.core
        let manager = DownloadManager(
            core: core, settings: settings, cache: app.cache, local: app.local, transfer: transfers, pendingFile: scratch.folder.appending(path: "queue.json"), checkRoom: { room.isSpare },
            encode: { song in
                transfers.encodings += 1
                return core.encodeSong(song: song)
            },
            resolve: { song, _ in
                transfers.resolving?(song)
                let suffix = transfers.modKeys.contains(song.key) ? "#neri-mod=test" : ""
                return ResolvedStream(
                    url: "https://example.invalid/song.mp3" + suffix, headers: [:], mimeType: nil, fileExtension: "mp3", contentLength: 0, bitrateKbps: 0,
                    cacheKey: UUID().uuidString, isLocalFile: false, isKept: false, isPreview: false, quality: nil, levelId: nil, levelName: nil,
                    resolvedAtMs: 0, videoId: nil, videoPart: 0, replacement: nil, roomUrl: nil, isLive: false
                )
            }
        )
        manager.networkChanged(online: false, cellular: false)
        await manager.restore()
        return manager
    }

    @Test func expensiveNetworksFreeSlotsForManualDownloadsAndWithdrawMods() async throws {
        let name = "test.downloads.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let settings = AppSettings(store: store), transfers = Transfers()
        settings.download.parallel = 2
        settings.download.overCellular = true
        let queue = await manager(transfers, settings: settings)
        let automatic = song("9100000005"), mod = song("9100000006"), manual = song("9100000007")
        transfers.modKeys = [mod.key]
        queue.networkChanged(online: true, cellular: false)
        queue.add([automatic, mod], wifiOnly: true)
        queue.add([manual])
        await transfers.waitForRequests(2)
        let old = try #require(transfers.requests.first { $0.job.key == mod.key })
        #expect(old.job.isFromMod == true)
        #expect(transfers.requests.allSatisfy { !$0.overCellular && !$0.overExpensive })
        #expect(queue.state(of: manual) == .waiting)
        queue.networkChanged(online: true, cellular: true)
        await transfers.waitForRequests(3)
        #expect(Set(transfers.cancelled) == [automatic.key, mod.key])
        #expect(transfers.preserving.contains(automatic.key))
        let allowed = try #require(transfers.requests.last)
        #expect(allowed.job.key == manual.key && allowed.overCellular && allowed.overExpensive)
        queue.handle(.progress(old.job, 0.9))
        #expect(queue.state(of: mod) == .waiting && queue.state(of: automatic) == .waiting)
        queue.add([mod])
        await transfers.waitForRequests(4)
        let promoted = try #require(transfers.requests.last)
        #expect(promoted.job.key == mod.key && promoted.overCellular && promoted.overExpensive)
        #expect(promoted.job.attempt != old.job.attempt)
        queue.cancel([manual.key])
        queue.networkChanged(online: true, cellular: false)
        await transfers.waitForRequests(5)
        let resumed = try #require(transfers.requests.last)
        #expect(resumed.job.key == automatic.key && !resumed.overCellular && !resumed.overExpensive)
        #expect(queue.round.total == 2 && queue.round.done == 0)
        queue.cancelAll()
    }

    @Test func wakingASubmittedAutomaticDownloadAppliesManualPermission() async throws {
        let name = "test.downloads.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let settings = AppSettings(store: store), transfers = Transfers()
        settings.download.overCellular = true
        let queue = await manager(transfers, settings: settings)
        let track = song("9100000008")
        queue.networkChanged(online: true, cellular: false)
        queue.add([track], wifiOnly: true)
        await transfers.waitForRequests(1)
        queue.add([track])
        await transfers.waitForRequests(2)
        #expect(transfers.cancelled == [track.key])
        #expect(transfers.requests.map(\.overCellular) == [false, true])
        #expect(transfers.requests.map(\.overExpensive) == [false, true])
        queue.networkChanged(online: true, cellular: true)
        #expect(queue.state(of: track) == .running(0) && transfers.cancelled.count == 1)
        queue.cancelAll()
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
        transfers.resolving = nil
        manager.handle(.failed(first.job, .storage))
        #expect(manager.state(of: manual) == .running(0))
        let replacement = try #require(transfers.requests.last { $0.job.key == manual.key })
        #expect(replacement.job.attempt != first.job.attempt)
        manager.networkChanged(online: true, cellular: true)
        #expect(manager.pending.allSatisfy { $0.state == .waiting })
        manager.handle(.interrupted(replacement.job))
        #expect(manager.state(of: manual) == .waiting)
        manager.networkChanged(online: true, cellular: false)
        await transfers.waitForRequests(7)
        #expect(transfers.requests.count == 7 && transfers.requests.suffix(3).allSatisfy { !$0.overCellular && !$0.overExpensive })
        let resumed = try #require(transfers.requests.last { $0.job.key == manual.key })
        manager.handle(.interrupted(resumed.job))
        await transfers.waitForRequests(8)
        let retried = try #require(transfers.requests.last)
        #expect(retried.job.key == manual.key && retried.job.attempt != resumed.job.attempt)
        #expect(!retried.overCellular && !retried.overExpensive)

        let withdrawn = transfers.cancelled
        settings.download.overCellular = true
        manager.cellularAllowanceChanged()
        #expect(transfers.cancelled == withdrawn, "还连着 Wi-Fi，放开流量不该让正在下的重来")
        manager.networkChanged(online: true, cellular: true)
        await transfers.waitForRequests(10)
        #expect(transfers.requests.count == 10)
        #expect(Set(transfers.cancelled.dropFirst(withdrawn.count)) == [manual.key, resolving.key, automatic.key])
        #expect(manager.state(of: automatic) == .waiting)
        #expect(transfers.requests.suffix(2).allSatisfy { $0.overCellular })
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

    @Test func restoredRequestsWithMismatchedPermissionsAreReplaced() async throws {
        let name = "test.downloads.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let transfers = Transfers(), settings = AppSettings(store: store)
        let track = song("9100000009")
        let queue = await manager(transfers, settings: settings)
        queue.add([track], wifiOnly: true)
        let old = DownloadJob(key: track.key, song: app.core.encodeSong(song: track), fileName: "old.mp3")
        transfers.restored = [(old, nil)]
        let restored = await manager(transfers, settings: settings)
        #expect(transfers.cancelled == [track.key] && restored.state(of: track) == .waiting)
        restored.networkChanged(online: true, cellular: false)
        await transfers.waitForRequests(1)
        let replacement = try #require(transfers.requests.first)
        #expect(replacement.job.attempt != nil && !replacement.overCellular && !replacement.overExpensive)
        restored.cancelAll()
    }

    @Test func resumeDataRequiresTheSameSourceAndNetworkPermissions() throws {
        let url = try #require(URL(string: "https://example.invalid/song.mp3"))
        var request = URLRequest(url: url)
        request.allowsCellularAccess = false
        request.allowsExpensiveNetworkAccess = false
        let bytes = Data([1, 2, 3])
        let partial = DownloadTransfer.Partial(request: request, data: bytes)
        #expect(partial.data(for: request) == bytes)
        var changed = request
        changed.allowsExpensiveNetworkAccess = true
        #expect(partial.data(for: changed) == nil)
        changed = request
        changed.allowsCellularAccess = true
        #expect(partial.data(for: changed) == nil)
        changed = request
        changed.setValue("bytes=100-", forHTTPHeaderField: "Range")
        #expect(partial.data(for: changed) == nil)
        changed = request
        changed.url = url.appending(path: "other")
        #expect(partial.data(for: changed) == nil)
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

    /// 应用自己加的才等空间，用户点的不管剩多少都下
    @Test func onlyAutomaticDownloadsWaitForSpace() async throws {
        let name = "test.downloads.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let transfers = Transfers(), settings = AppSettings(store: store), room = Room()
        settings.download.parallel = 1
        let queue = await manager(transfers, settings: settings, room: room)
        let automatic = (0..<3).map { song(String(9300000000 + $0)) }, all = song("9300000010")
        queue.networkChanged(online: true, cellular: false)
        queue.addAutomatically(automatic)
        await transfers.waitForRequests(1)
        // 下着第一首时空间不够了，这一首下完，后面的先等着
        room.isSpare = false
        queue.handle(.failed(transfers.requests[0].job, .unavailable))
        for _ in 0..<20 { await Task.yield() }
        #expect(transfers.requests.count == 1)
        #expect(queue.pending.dropFirst().allSatisfy { $0.state == .waiting && queue.hold(for: $0) == .space })
        // “全部下载”也只走 Wi-Fi，但那是用户点的
        queue.add([all], wifiOnly: true)
        await transfers.waitForRequests(2)
        #expect(transfers.requests.last?.job.key == all.key)
        queue.cancel([all.key])
        // 等着的那首自己去点一下，就不用再等
        queue.add([automatic[2]], wifiOnly: true)
        await transfers.waitForRequests(3)
        #expect(transfers.requests.last?.job.key == automatic[2].key)
        queue.cancel([automatic[2].key])
        // 重启以后照样等，腾出空间就接着下
        let restored = await manager(transfers, settings: settings, room: room)
        restored.networkChanged(online: true, cellular: false)
        for _ in 0..<20 { await Task.yield() }
        #expect(transfers.requests.count == 3)
        room.isSpare = true
        restored.startNext()
        await transfers.waitForRequests(4)
        #expect(transfers.requests.last?.job.key == automatic[1].key)
        room.isSpare = false
        restored.addAutomatically([song("9300000020")])
        #expect(!restored.pending.contains { $0.id.hasSuffix("9300000020") }, "空间不宽裕时不该再往里加")
        restored.cancelAll()
        queue.cancelAll()
    }

    /// 换过来源的那一份不是这首歌自己的录音，写完标签也要记得
    @Test func aReplacedRecordingKeepsItsOwnName() async throws {
        let track = song("9300000030"), file = scratch.folder.appending(path: "replaced.wav")
        let audio = try AVAudioFile(forWriting: file, settings: [AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: 44_100, AVNumberOfChannelsKey: 2, AVLinearPCMBitDepthKey: 16])
        let buffer = try #require(AVAudioPCMBuffer(pcmFormat: audio.processingFormat, frameCapacity: 4_410))
        buffer.frameLength = 4_410
        try audio.write(from: buffer)
        audio.close()
        #expect(Recording.name(of: track, at: file) == track.key)
        Recording.markReplaced(file)
        _ = try AudioTags.write([.init(name: "TITLE", value: "another")], cover: nil, to: file)
        let moved = scratch.folder.appending(path: "moved.wav")
        try FileManager.default.moveItem(at: file, to: moved)
        let name = try #require(Recording.name(of: track, at: moved))
        #expect(name != track.key && name == SongSource.file(moved).identity())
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

    /// 撤回以后文件名就可能分给别的歌，刚好在这时收完的那个不能把它覆盖掉
    @Test func aWithdrawnResultCannotReplaceAnotherFile() throws {
        // 系统的回调先都压着，撤回之后任务还没有结束
        let queue = OperationQueue()
        queue.maxConcurrentOperationCount = 1
        queue.isSuspended = true
        let transfer = DownloadTransfer(configuration: .ephemeral, delegateQueue: queue)
        let request = URLRequest(url: try #require(URL(string: "http://127.0.0.1:9/a.mp3")))
        let late = scratch.folder.appending(path: "late"), target = scratch.folder.appending(path: "A.mp3")
        try Data("old".utf8).write(to: late)
        try Data("new".utf8).write(to: target)
        transfer.start(request, job: DownloadJob(key: "k", song: "s", fileName: "A.mp3", attempt: UUID()))
        let withdrawn = ObjectIdentifier(try #require(transfer.tasks["k"]))
        transfer.cancel("k", preservingProgress: false)
        #expect(try !transfer.place(late, at: target, for: withdrawn))
        #expect(try Data(contentsOf: target) == Data("new".utf8))

        transfer.start(request, job: DownloadJob(key: "k", song: "s", fileName: "A.mp3", attempt: UUID()))
        let current = ObjectIdentifier(try #require(transfer.tasks["k"]))
        #expect(try transfer.place(late, at: target, for: current))
        #expect(try Data(contentsOf: target) == Data("old".utf8))
        transfer.cancel("k", preservingProgress: false)
        queue.isSuspended = false
    }

    /// 编号跟着任务交给系统，重启以后还认得；旧版本交出去的没有编号，也读得出来
    @Test func theAttemptIsKeptWithTheTask() throws {
        let job = DownloadJob(key: "k", song: "s", fileName: "a.mp3", attempt: UUID())
        #expect(try JSONDecoder().decode(DownloadJob.self, from: JSONEncoder().encode(job)).attempt == job.attempt)
        #expect(try JSONDecoder().decode(DownloadJob.self, from: Data(#"{"key":"k","song":"s","fileName":"a.mp3"}"#.utf8)).attempt == nil)
    }
}
