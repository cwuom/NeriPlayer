import Foundation
import NeriCore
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
