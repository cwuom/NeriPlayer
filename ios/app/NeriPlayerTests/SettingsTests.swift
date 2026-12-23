import Foundation
import Testing
@testable import NeriPlayer

struct SettingsTests {
    @Test func plainFileLeavesLoginsOut() throws {
        let data = try SettingsFile.write(.init(settings: ["accent": "indigo"], logins: "secret"), password: nil)
        #expect(!String(decoding: data, as: UTF8.self).contains("secret"))
        let content = try SettingsFile.read(data, password: nil)
        #expect(content.settings["accent"] as? String == "indigo")
        #expect(content.logins == nil)
    }

    @Test func encryptedFileNeedsTheRightPassword() throws {
        let data = try SettingsFile.write(.init(settings: ["accent": "indigo"], logins: "secret"), password: "correct horse")
        let text = String(decoding: data, as: UTF8.self)
        #expect(!text.contains("secret") && !text.contains("accent"))
        #expect(throws: SettingsFile.Failure.needsPassword) { try SettingsFile.read(data, password: nil) }
        #expect(throws: SettingsFile.Failure.wrongPassword) { try SettingsFile.read(data, password: "wrong horse") }
        #expect(try SettingsFile.read(data, password: "correct horse").logins == "secret")
    }

    @Test func foreignFilesAreRejected() {
        for text in ["", "{}", #"{"type":"other","content":{"settings":{}}}"#, #"{"type":"neriplayer.ios.settings"}"#] {
            #expect(throws: SettingsFile.Failure.unreadable) { try SettingsFile.read(Data(text.utf8), password: nil) }
        }
    }

    /// 旧版本存下的顺序里没有新加的板块，它要补在后面而不是消失
    @Test func homeKeepsNewBlocks() {
        var layout = HomeLayout()
        let all = layout.blocks
        #expect(all.count > 2)
        layout.order = [all[2].id, "gone", all[0].id]
        #expect(layout.blocks.count == all.count)
        #expect(layout.blocks.first?.id == all[2].id)
        layout.hidden = [all[0].id]
        #expect(!layout.visible.contains { $0.id == all[0].id })
    }

    @Test func outputButtonStaysInTheMiddle() {
        var settings = PlaybackSettings()
        #expect(settings.shownTools == [.queue, .vocals, .output, .lyrics, .playlist])
        settings.addTool(.sleep)
        settings.addTool(.insight)
        #expect(settings.shownTools == [.queue, .vocals, .lyrics, .output, .playlist, .sleep, .insight])
        // 拖别的按钮，它还在中间
        settings.moveTools(from: [0], to: 7)
        #expect(settings.shownTools == [.vocals, .lyrics, .playlist, .output, .sleep, .insight, .queue])
        settings.removeTool(.vocals)
        settings.removeTool(.lyrics)
        #expect(settings.shownTools == [.playlist, .sleep, .output, .insight, .queue])
        // 用户亲手拖到最前面的就不再动它
        settings.moveTools(from: [2], to: 0)
        settings.addTool(.sound)
        #expect(settings.shownTools == [.output, .playlist, .sleep, .insight, .queue, .sound])
        settings.removeTool(.output)
        settings.addTool(.output)
        #expect(PlayerTool.isCentered(settings.shownTools))
        settings.resetTools()
        #expect(settings.shownTools == PlayerTool.standard)
    }

    @Test func widgetProgressRunsFromTheSavedMoment() throws {
        let now = Date.now
        var song = NowPlayingSnapshot(
            key: "a", title: "", artist: "", isPlaying: true, isMoving: true, isFavorite: false, position: 30, duration: 100, rate: 2, at: now, hasCover: false
        )
        let interval = try #require(song.interval)
        #expect(abs(interval.lowerBound.timeIntervalSince(now) + 15) < 0.01)
        #expect(abs(interval.upperBound.timeIntervalSince(now) - 35) < 0.01)
        #expect(abs(song.date(of: 50).timeIntervalSince(now) - 10) < 0.01)
        song.isMoving = false
        #expect(song.interval == nil)
        #expect(try JSONDecoder().decode(NowPlayingSnapshot.self, from: JSONEncoder().encode(song)) == song)
    }
}
