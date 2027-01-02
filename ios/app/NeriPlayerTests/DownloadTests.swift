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

    private func manager(_ transfers: Transfers, settings: AppSettings, room: Room = Room(), approve: (@MainActor ([Song]) async throws -> [Song])? = nil) async -> DownloadManager {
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
            },
            approve: approve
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

    /// 自动下的和用户点的都在等模组回答，不管谁先等到，用户点过的都不再等空间和 Wi-Fi
    @Test(arguments: [false, true]) func aSongTheUserAskedForDoesNotWaitForSpace(isFromMod: Bool) async throws {
        let name = "test.downloads.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let transfers = Transfers(), settings = AppSettings(store: store), room = Room(), track = song("9300000040")
        settings.download.overCellular = true
        var answers: [CheckedContinuation<Void, Never>] = []
        let queue = await manager(transfers, settings: settings, room: room) { songs in
            await withCheckedContinuation { answers.append($0) }
            return songs
        }
        func waitForAnswers(_ count: Int) async { for _ in 0..<100 where answers.count < count { await Task.yield() } }
        queue.networkChanged(online: true, cellular: true)
        queue.addAutomatically([track])
        await waitForAnswers(1)
        if isFromMod { Task { await queue.start([track]) } } else { queue.add([track]) }
        await waitForAnswers(2)
        try #require(answers.count == 2 && queue.pending.isEmpty)
        room.isSpare = false
        answers[0].resume()
        for _ in 0..<20 { await Task.yield() }
        #expect(transfers.requests.isEmpty && queue.pending.map(\.id) == [track.key])
        answers[1].resume()
        await transfers.waitForRequests(1)
        #expect(transfers.requests.map(\.job.key) == [track.key])
        queue.cancelAll()
    }

    /// 在应用里删掉下载、腾出空间以后，不用切到后台再回来
    @Test func deletingADownloadLetsWaitingSongsContinue() async throws {
        let name = "test.downloads.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let transfers = Transfers(), settings = AppSettings(store: store), room = Room(), track = song("9300000041")
        let queue = await manager(transfers, settings: settings, room: room)
        queue.addAutomatically([track])
        room.isSpare = false
        queue.networkChanged(online: true, cellular: false)
        for _ in 0..<20 { await Task.yield() }
        #expect(transfers.requests.isEmpty && queue.hold(for: queue.pending[0]) == .space)
        room.isSpare = true
        try await queue.delete(song("9300000042"))
        await transfers.waitForRequests(1)
        #expect(transfers.requests.map(\.job.key) == [track.key])
        queue.cancelAll()
    }

    /// 换过来源的那一份不是这首歌自己的录音，写完标签也要记得
    @Test func aReplacedRecordingKeepsItsOwnName() async throws {
        let track = song("9300000030"), file = scratch.folder.appending(path: "replaced.flac")
        let audio = try AVAudioFile(forWriting: file, settings: [AVFormatIDKey: kAudioFormatFLAC, AVSampleRateKey: 44_100, AVNumberOfChannelsKey: 2])
        let buffer = try #require(AVAudioPCMBuffer(pcmFormat: audio.processingFormat, frameCapacity: 44_100))
        buffer.frameLength = 44_100
        try audio.write(from: buffer)
        audio.close()
        #expect(RecordingID.name(of: track, at: file) == track.key)
        RecordingID.markReplaced(file)
        #expect(try AudioTags.write([.init(name: "TITLE", value: "another")], cover: nil, to: file))
        let moved = scratch.folder.appending(path: "moved.flac")
        try FileManager.default.moveItem(at: file, to: moved)
        let name = try #require(RecordingID.name(of: track, at: moved))
        #expect(name != track.key && RecordingID.name(of: song("9300000032"), at: moved) != name)
        // 预处理听的就是这个文件，结果要存在播放时去找的名字下
        #expect(await prepared(track) { moved }.recording() == name)
    }

    private func prepared(_ track: Song, downloaded: @escaping () async -> URL?) -> SongAudio {
        SongAudio(song: track, core: app.core, cache: app.cache, network: StreamNetwork(queue: app.cache.queue, isLocal: true), downloaded: downloaded, canDownload: { false }, wifi: { nil })
    }

    /// 不同目录里的两份文件，名字、大小、时间都可能一样
    @Test func filesThatLookTheSameAreToldApart() throws {
        let time = Date(timeIntervalSince1970: 1_700_000_000)
        func write(_ folder: String, _ text: String) throws -> URL {
            let url = scratch.folder.appending(path: "\(folder)/song.mp3")
            try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try Data(text.utf8).write(to: url)
            try FileManager.default.setAttributes([.modificationDate: time], ofItemAtPath: url.path)
            return url
        }
        func local(_ folder: String) -> Song {
            Song(
                platform: .local, id: "\(folder)/song.mp3", title: "song", artist: "", album: "", durationMs: 1000, coverUrl: nil, artists: [], albumId: nil,
                partId: 0, relativePath: "\(folder)/song.mp3", subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
            )
        }
        let one = try write("one", "first"), other = try write("other", "again")
        let name = try #require(RecordingID.name(of: local("one"), at: one))
        #expect(RecordingID.name(of: local("other"), at: other) != name)
        // 换了内容，以前的结果就不能用了
        #expect(RecordingID.name(of: local("one"), at: try write("one", "longer than before")) != name)
    }

    /// 不做了以后才查完要不要声音的，不能再去下载
    @Test func aClosedSongIsNotFetched() async {
        var isAsked = false
        let audio = prepared(song("9300000033")) {
            isAsked = true
            return nil
        }
        audio.close()
        await #expect(throws: CancellationError.self) { try await audio.get() }
        #expect(!isAsked)
    }

    /// 边放边算和预处理同时要一首：只取一次。谁不等了马上就走，别处照样拿得到；都不用了才收掉
    @Test func twoListenersShareOneCopy() async throws {
        let track = song("9300000034"), file = try SpatialTests.song(in: scratch.folder)
        var asked = 0, isOpen = false
        let audio = prepared(track) {
            asked += 1
            while !isOpen, (try? await Task.sleep(for: .milliseconds(5))) != nil {}
            return file
        }
        #expect(audio.join() && audio.join())
        let waiting = (0..<3).map { _ in
            Task {
                defer { audio.close() }
                return try await audio.get().seconds
            }
        }
        try await Task.sleep(for: .milliseconds(50))
        waiting[0].cancel()
        await #expect(throws: CancellationError.self) { try await waiting[0].value }
        isOpen = true
        #expect(try await waiting[1].value == 8)
        #expect(try await waiting[2].value == 8)
        #expect(asked == 1 && !audio.join())
    }

    @Test func aSongInUseIsNotOpenedAgain() {
        let preparer = app.preparer, one = preparer.sound(of: song("9300000035")), same = preparer.sound(of: song("9300000035")), other = preparer.sound(of: song("9300000036"))
        #expect(one === same && one !== other)
        one.close()
        #expect(preparer.sound(of: song("9300000035")) === same)
        for _ in 0..<2 { same.close() }
        let later = preparer.sound(of: song("9300000035"))
        #expect(later !== same)
        [later, other].forEach { $0.close() }
    }

    /// 名字定了以后才下载好的可能是另一份录音，不能算到这个名字下
    @Test func aDownloadThatArrivesLateIsNotMixedIn() async throws {
        let track = song("9300000031")
        var file: URL?
        let audio = prepared(track) { file }
        #expect(await audio.recording() == track.key)
        file = scratch.folder.appending(path: "late.wav")
        try Data("late".utf8).write(to: file!)
        #expect(await audio.recording() == track.key)
        // 没有网时应该等网络，而不是去听刚下载好的那份
        await #expect(throws: SongAudio.Trouble.metered) { try await audio.get() }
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
        #expect(try transfer.place(late, at: target, for: withdrawn) == nil)
        #expect(try Data(contentsOf: target) == Data("new".utf8))

        transfer.start(request, job: DownloadJob(key: "k", song: "s", fileName: "A.mp3", attempt: UUID()))
        let current = ObjectIdentifier(try #require(transfer.tasks["k"]))
        let placed = try #require(try transfer.place(late, at: target, for: current))
        #expect(placed.lastPathComponent == "A (1).mp3", "名字已经被占了就往后排，不盖掉别人的")
        #expect(try Data(contentsOf: placed) == Data("old".utf8))
        #expect(try Data(contentsOf: target) == Data("new".utf8))

        // 往后排的时候，另一首歌定好、还没下完的名字也要让开
        try Data("third".utf8).write(to: late)
        transfer.start(request, job: DownloadJob(key: "other", song: "s", fileName: "A (2).mp3", attempt: UUID()))
        #expect(try transfer.place(late, at: target, for: current)?.lastPathComponent == "A (3).mp3")
        transfer.cancel("k", preservingProgress: false)
        transfer.cancel("other", preservingProgress: false)
        queue.isSuspended = false
    }

    /// 从本机的服务器真的下一首，给出最后的结果
    private func outcome(from server: RangeServer, bytes: Int, fileName: String) async throws -> DownloadTransfer.Event {
        let transfer = DownloadTransfer(configuration: .ephemeral)
        var result: DownloadTransfer.Event?
        transfer.onEvent = { event in
            if case .progress = event { return }
            result = result ?? event
        }
        var request = URLRequest(url: server.url)
        request.setValue("bytes=0-\(bytes - 1)", forHTTPHeaderField: "Range")
        transfer.start(request, job: DownloadJob(key: "k", song: "s", fileName: fileName, attempt: UUID()))
        for _ in 0..<500 where result == nil { try await Task.sleep(for: .milliseconds(20)) }
        return try #require(result)
    }

    /// 下载的时候用户从“文件”应用放进来一个同名的，那是他的，不能盖掉
    @Test func aFileTheUserPutThereIsKept() async throws {
        let body = Data(repeating: 7, count: 4096), name = "test-\(UUID().uuidString)"
        let mine = DownloadManager.folder.appending(path: "\(name).mp3"), ours = DownloadManager.folder.appending(path: "\(name) (1).mp3")
        defer { for file in [mine, ours] { try? FileManager.default.removeItem(at: file) } }
        try Data("mine".utf8).write(to: mine)
        let result = try await outcome(from: RangeServer(body, type: "audio/mpeg"), bytes: body.count, fileName: mine.lastPathComponent)
        #expect(try Data(contentsOf: mine) == Data("mine".utf8))
        guard case .finished(let job, 4096) = result else { Issue.record("\(result)"); return }
        #expect(job.fileName == ours.lastPathComponent, "记录里写的要是真正放下的那个")
        #expect(try Data(contentsOf: ours) == body)
    }

    /// 只给了一段又没写明一共有多长，说不准是不是整首
    @Test func aPieceOfUnknownLengthIsNotASong() async throws {
        let server = try await RangeServer(Data(repeating: 7, count: 4096), type: "audio/mpeg"), name = "test-\(UUID().uuidString).mp3"
        server.manner.withLock { $0 = .unknownTotal }
        defer { try? FileManager.default.removeItem(at: DownloadManager.folder.appending(path: name)) }
        let result = try await outcome(from: server, bytes: 1024, fileName: name)
        guard case .failed(_, .badResponse) = result else { Issue.record("\(result)"); return }
        #expect(!FileManager.default.fileExists(atPath: DownloadManager.folder.appending(path: name).path))
    }

    /// “用移动网络继续下载”只管这时排着的，重启也还算数，设置里的偏好和以后再加的不受影响
    @Test func continuingOverCellularCountsForTheseSongsOnly() async throws {
        let name = "test.downloads.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let settings = AppSettings(store: store), transfers = Transfers()
        settings.download.parallel = 1
        let queue = await manager(transfers, settings: settings)
        let first = song("9300000001"), second = song("9300000002"), later = song("9300000003")
        queue.networkChanged(online: true, cellular: true)
        queue.add([first])
        queue.add([second], wifiOnly: true)
        #expect(queue.isWaitingForWifi && transfers.requests.isEmpty)
        queue.continueOverCellular()
        await transfers.waitForRequests(1)
        #expect(transfers.requests.last?.job.key == first.key && transfers.requests.last?.overCellular == true)
        #expect(!settings.download.overCellular && !queue.isWaitingForWifi)

        queue.add([later])
        #expect(queue.isWaitingForWifi)
        #expect(queue.hold(for: [first]) == nil, "放行过的已经在下了")
        #expect(queue.hold(for: [first, later]) == .wifiOnly && queue.hold(for: [song("9300000004")]) == .wifiOnly)
        #expect(queue.hold(for: [first, song("9300000004")]) == .wifiOnly, "还有一首没排进来，它是要等的")
        queue.cancel([first.key])
        await transfers.waitForRequests(2)
        #expect(transfers.requests.last?.job.key == second.key && transfers.requests.last?.overCellular == true)

        let restored = await manager(transfers, settings: settings)
        restored.networkChanged(online: true, cellular: true)
        await transfers.waitForRequests(3)
        #expect(transfers.requests.last?.job.key == second.key && transfers.requests.last?.overCellular == true)
        restored.cancel([second.key])
        for _ in 0..<50 { await Task.yield() }
        #expect(transfers.requests.count == 3 && restored.state(of: later) == .waiting, "后来加的还等着 Wi-Fi")
        // 下完或者取消以后再下，要重新问
        restored.add([second])
        for _ in 0..<50 { await Task.yield() }
        #expect(transfers.requests.count == 3 && restored.isWaitingForWifi)
        restored.cancelAll()
    }

    /// 上一版留下的排队清单和交给系统的下载接着用，不重新下，也不改用户放开流量的设置
    @Test func theQueueOfTheLastReleaseGoesOn() async throws {
        func old(_ id: String) -> String {
            #"{\"platform\":\"NETEASE\",\"id\":\"\#(id)\",\"title\":\"旧\",\"artist\":\"\",\"album\":\"\",\"durationMs\":1000}"#
        }
        let ids = ["9400000001", "9400000002", "9400000003", "9400000004"]
        let queued = """
        [{"song":"\(old(ids[0]))","wifiOnly":false},{"song":"\(old(ids[1]))","wifiOnly":true},
        {"song":"\(old(ids[2]))","wifiOnly":false,"failure":"UNAVAILABLE"},{"song":"\(old(ids[3]))","wifiOnly":false}]
        """
        try Data(queued.utf8).write(to: scratch.folder.appending(path: "queue.json"))
        let name = "test.downloads.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let settings = AppSettings(store: store), transfers = Transfers()
        settings.download.overCellular = true
        let handedOver = try JSONDecoder().decode(DownloadJob.self, from: Data(#"{"key":"netease:\#(ids[3])","song":"","fileName":"旧.mp3"}"#.utf8))
        transfers.restored = [(handedOver, true)]
        let queue = await manager(transfers, settings: settings)
        #expect(queue.pending.map(\.song.id) == ids)
        #expect(queue.state(of: song(ids[2])) == .failed(.unavailable))
        #expect(queue.state(of: song(ids[3])) == .running(0) && transfers.cancelled.isEmpty)
        queue.networkChanged(online: true, cellular: true)
        await transfers.waitForRequests(1)
        #expect(transfers.requests.map(\.job.key) == [song(ids[0]).key] && transfers.requests.first?.overCellular == true)
        #expect(queue.state(of: song(ids[1])) == .waiting && queue.isWaitingForWifi, "自动下的收藏还是只走 Wi-Fi")
        #expect(settings.download.overCellular)

        // 装回上一版，它读这份清单时也要认得
        struct Old: Decodable { var song: String, wifiOnly: Bool, failure: String? }
        let saved = try JSONDecoder().decode([Old].self, from: Data(contentsOf: scratch.folder.appending(path: "queue.json")))
        #expect(saved.map(\.wifiOnly) == [false, true, false, false])
        queue.cancelAll()
    }

    /// 单 P 视频有带分 P 和不带的两种编号，下过一种就算下过了
    @Test func aVideoDownloadedUnderItsOtherNumberIsNotDownloadedAgain() async throws {
        func video(part: Int64, length: Int64) -> Song {
            Song(
                platform: .bilibili, id: "BV1test00001", title: "视频", artist: "", album: "", durationMs: length, coverUrl: nil, artists: [], albumId: nil,
                partId: part, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
            )
        }
        let name = "test.downloads.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let saved = video(part: 11, length: 212_000), found = video(part: 0, length: 213_000), longer = video(part: 0, length: 900_000)
        let file = DownloadManager.folder.appending(path: "test-\(UUID().uuidString).m4a")
        try Data(repeating: 1, count: 64).write(to: file)
        try await app.core.saveDownload(record: DownloadRecord(song: saved, fileName: file.lastPathComponent, sizeBytes: 64, mimeType: nil, quality: nil))
        let queue = await manager(Transfers(), settings: AppSettings(store: store))
        #expect(queue.isDownloaded(saved) && queue.isDownloaded(found) && !queue.isDownloaded(longer))
        queue.add([found])
        #expect(queue.pending.isEmpty)
        try await queue.delete(found)
        #expect(!FileManager.default.fileExists(atPath: file.path) && !queue.isDownloaded(saved))
        #expect(try await app.core.downloads().allSatisfy { $0.song.id != saved.id })
        queue.add([found])
        #expect(queue.pending.count == 1)
        queue.cancelAll()
    }

    /// 后来加的第二段碰巧和旧收藏里的第一段一样长。删它、下它，都不能动第一段的文件
    @Test func anotherPartOfAVideoHasItsOwnFile() async throws {
        func video(_ title: String, album: String, part: Int64, length: Int64) -> Song {
            Song(
                platform: .bilibili, id: "BV1test00002", title: title, artist: "某人", album: album, durationMs: length, coverUrl: nil, artists: [ArtistRef(id: "1", name: "某人")],
                albumId: nil, partId: part, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
            )
        }
        let name = "test.downloads.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let first = video("视频", album: "", part: 0, length: 180_000), second = video("第二段", album: "视频", part: 12, length: 181_000)
        let file = DownloadManager.folder.appending(path: "test-\(UUID().uuidString).m4a")
        try Data(repeating: 1, count: 64).write(to: file)
        try await app.core.saveDownload(record: DownloadRecord(song: first, fileName: file.lastPathComponent, sizeBytes: 64, mimeType: nil, quality: nil))
        let queue = await manager(Transfers(), settings: AppSettings(store: store))
        #expect(queue.isDownloaded(first) && !queue.isDownloaded(second))
        queue.add([second])
        #expect(queue.pending.count == 1)
        queue.cancelAll()
        try? await queue.delete(second)
        #expect(FileManager.default.fileExists(atPath: file.path) && queue.isDownloaded(first))
        try await queue.delete(first)
        #expect(!FileManager.default.fileExists(atPath: file.path))
    }

    /// 编号跟着任务交给系统，重启以后还认得；旧版本交出去的没有编号，也读得出来
    @Test func theAttemptIsKeptWithTheTask() throws {
        let job = DownloadJob(key: "k", song: "s", fileName: "a.mp3", attempt: UUID())
        #expect(try JSONDecoder().decode(DownloadJob.self, from: JSONEncoder().encode(job)).attempt == job.attempt)
        #expect(try JSONDecoder().decode(DownloadJob.self, from: Data(#"{"key":"k","song":"s","fileName":"a.mp3"}"#.utf8)).attempt == nil)
    }
}
