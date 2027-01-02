import Foundation
import NeriCore
import Synchronization
import Testing
import UIKit
@testable import NeriPlayer

struct SettingsTests {
    /// 会改动服务器的开关默认关着，恢复默认时也要关上
    @Test func favoritesStayOffTheServersUntilAsked() throws {
        let name = "test.servers.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        #expect(!AppSettings(store: store).syncsServerLikes)
        AppSettings(store: store).syncsServerLikes = true
        #expect(AppSettings(store: store).syncsServerLikes)
        AppSettings(store: store).reset()
        #expect(!AppSettings(store: store).syncsServerLikes)
    }

    /// 打拼音、首字母和英文名都找得到，名称对得上的排在只是同一页的前面
    @Test func settingsAreFoundByPinyinAndByEnglishName() {
        func first(_ query: String) -> String? { SettingEntry.matching(query).first?.title.key }
        #expect(first("均衡器") == "均衡器")
        #expect(first("junhengqi") == "均衡器" && first("jhq") == "均衡器")
        #expect(first("equalizer") == "均衡器" && first("equalzer") == "均衡器")
        #expect(first("lx") == "洛雪音源" && first("luoxue") == "洛雪音源")
        #expect(first("wifi 音质") == "Wi‑Fi 下的音质")
        let lyrics = SettingEntry.matching("歌词").map(\.title.key)
        #expect(lyrics.first == "歌词" && (lyrics.firstIndex(of: "歌词大小") ?? .max) < (lyrics.firstIndex(of: "默认提前显示") ?? .min))
        #expect(first("lyric size") == "歌词大小")
        #expect(SettingEntry.matching("  ").isEmpty && SettingEntry.matching("没有这一项").isEmpty)
    }

    /// 筛选收藏的歌单时每个词都要对得上，先后不变
    @Test func savedPlaylistsAreFilteredByPinyin() {
        let lists = [("夜晚的歌", "张三"), ("Café", "李四"), ("晚安", "张三")].map {
            CollectionRef(platform: .netease, kind: .playlist, id: $0.0, title: $0.0, subtitle: $0.1, coverUrl: nil, trackCount: 0, playCount: 0, highlights: [], ownerId: "", isEditable: false, isPublic: false)
        }
        #expect(lists.matching("zs").map(\.title) == ["夜晚的歌", "晚安"])
        #expect(lists.matching("wanan zhang").map(\.title) == ["晚安"])
        #expect(lists.matching("cafe").map(\.title) == ["Café"])
        #expect(lists.matching("").count == 3)
    }

    /// 杜比在这里选不了，一起听时房主放的可能就是它，名字要照实显示
    @Test func aStreamIsNamedByWhatItReallyIs() {
        #expect(AudioQuality.dolby.title(on: .bilibili).key == "杜比全景声")
        #expect(!AudioQuality.options(for: .bilibili).contains(.dolby))
        #expect(AudioQuality.dolby.title(on: .youtube).key == AudioQuality.lossless.title(on: .youtube).key)
    }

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

    /// 旧版本存下的设置里没有新加的项，认不出的值也不能让整份设置作废
    @Test func olderLookSettingsKeepTheirValues() {
        let look = SettingsCoder.decode(Data(#"{"customAccent":255,"controlSize":"huge","textSize":"large"}"#.utf8), fallback: LookSettings())
        #expect(look.customAccent == 255 && look.textSize == .large)
        #expect(look.controlSize == .medium && look.lyricControlSize == .medium && look.savedAccents.isEmpty)
    }

    /// 更新以后不喜欢名单直接管到歌单播放，关掉的要传到核心里
    @Test func dislikedSongsAreSkippedUnlessSwitchedOff() {
        let older = SettingsCoder.decode(Data(#"{"skipsSegments":true}"#.utf8), fallback: PlaybackSettings())
        #expect(older.skipsSegments && older.skipsDisliked && older.options(onCellular: false).skipsDisliked)
        let off = SettingsCoder.decode(Data(#"{"skipsDisliked":false}"#.utf8), fallback: PlaybackSettings())
        #expect(!off.options(onCellular: true).skipsDisliked)
    }

    /// 更新以后照旧在哪里都同步，改过的写进备份，恢复默认时也回来
    @Test func syncingOnWifiOnlyStartsOff() throws {
        let name = "test.wifi.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let settings = AppSettings(store: store)
        #expect(!settings.syncsOnWifiOnly)
        settings.syncsOnWifiOnly = true
        let archive = settings.archive()
        #expect(AppSettings(store: store).syncsOnWifiOnly && archive["sync.wifi.only"] as? Bool == true)
        settings.reset()
        #expect(!settings.syncsOnWifiOnly)
        settings.restore(archive)
        #expect(settings.syncsOnWifiOnly)
    }

    /// 更新以后照旧在充电时分析，单独关掉以后正在放的歌还是分析
    @Test func analyzingWhileChargingCanBeTurnedOffAlone() {
        var settings = SettingsCoder.decode(Data(#"{"findsMood":false}"#.utf8), fallback: InsightSettings())
        #expect(!settings.findsMood && settings.analyzesWhileCharging)
        settings.analyzesDownloads = false
        #expect(settings.isOn && !settings.analyzesWhileCharging)
    }

    @Test func theNextSongWaitsOnlyWhenSavingData() {
        let settings = PlaybackSettings()
        #expect(!settings.options(onCellular: true).preparesLate && settings.options(onCellular: true, savesData: true).preparesLate)
    }

    @Test func resetBringsEverythingBackExceptTheWelcome() throws {
        let name = "test.reset.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let settings = AppSettings(store: store)
        settings.hasOnboarded = true
        settings.acceptedStatement = Statement.version
        settings.look.controlSize = .large
        settings.historySyncMinutes = 30
        settings.cacheLimitMegabytes = 0
        settings.reset()
        #expect(settings.look == LookSettings() && settings.historySyncMinutes == 10 && settings.cacheLimitMegabytes == 1024)
        #expect(settings.hasOnboarded && settings.hasConsented)
        let reopened = AppSettings(store: store)
        #expect(reopened.look == LookSettings() && reopened.hasConsented)
    }

    /// 没改过的设置也要能换回来，存的地方里本来没有它们
    @Test func undoingAnImportBringsBackWhatWasNeverChanged() throws {
        let name = "test.undo.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let settings = AppSettings(store: store)
        settings.look.controlSize = .large
        let before = settings.copy()
        settings.restore(["look.appearance": "dark", "look.accent": "pink", "sync.history.minutes": 30, "favorites.target": "LOCAL"])
        settings.sound.levels = true
        #expect(settings.appearance == .dark && settings.historySyncMinutes == 30)
        settings.take(from: before)
        #expect(settings.appearance == .system && settings.historySyncMinutes == 10 && settings.sound == SoundSettings())
        #expect(settings.accent == .neri && settings.favoriteTarget == before.favoriteTarget && settings.look.controlSize == .large)
        #expect(AppSettings(store: store).appearance == .system)
    }

    /// 只崩过一次可能是碰巧，连着两次才停下来，用上了才重新算
    @Test func safeModeWaitsForTheSecondCrash() throws {
        let name = "test.launch.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        for isLast in [false, true] {
            let tally = LaunchTally(store: store)
            #expect(!tally.isSafeMode)
            tally.begin()
            #expect(LaunchTally(store: store).isSafeMode == isLast)
        }
        // 安全模式里又退出，下次还在安全模式
        LaunchTally(store: store).begin()
        #expect(LaunchTally(store: store).isSafeMode)
        LaunchTally(store: store).settled()
        #expect(!LaunchTally(store: store).isSafeMode)
    }

    /// 只有窗口出来以后没用上的才算，系统在后台拉起来又收走的不算
    @Test func backgroundLaunchesAreNotCounted() throws {
        let name = "test.launch.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        for _ in 1...3 {
            let tally = LaunchTally(store: store)
            tally.begin()
            tally.built()
            #expect(!LaunchTally(store: store).isSafeMode)
        }
    }

    /// 没自己选过平台时，搜索默认跟着地区走
    @Test func theFirstSearchPlatformFollowsTheRegion() throws {
        let name = "test.region.\(UUID())", store = try #require(UserDefaults(suiteName: name))
        defer { store.removePersistentDomain(forName: name) }
        let settings = AppSettings(store: store)
        settings.content.region = .mainland
        #expect(settings.searchPlatform == .netease)
        settings.content.region = .international
        #expect(settings.searchPlatform == .youtube)
        settings.searchPlatform = .bilibili
        settings.content.region = .mainland
        #expect(settings.searchPlatform == .bilibili && AppSettings(store: store).searchPlatform == .bilibili)
    }

    /// 引导的进度条按章节走，每一步都要落在某一章里，顺序不能倒回去
    @Test func welcomeStepsFollowTheirChapters() {
        let chapters = WelcomeStep.allCases.map(\.chapter.rawValue)
        #expect(chapters == chapters.sorted() && Set(chapters).count == WelcomeChapter.allCases.count)
        #expect(WelcomeStep.privacy.rawValue < WelcomeStep.accounts.rawValue)
        #expect(Set(WelcomeStep.allCases.map(\.page)).count == WelcomeStep.allCases.count - 1)
    }

    /// 旧版本存下的顺序里没有新加的板块，它要补在后面而不是消失
    @Test func homeKeepsNewBlocks() {
        var layout = HomeLayout()
        let all = layout.blocks(isInternational: false)
        #expect(all.count > 2)
        layout.order = [all[2].id, "gone", all[0].id]
        #expect(layout.blocks(isInternational: false).count == all.count)
        #expect(layout.blocks(isInternational: false).first?.id == all[2].id)
        layout.hidden = [all[0].id]
        #expect(!layout.visible(isInternational: false).contains { $0.id == all[0].id })
    }

    /// 音源模组放进首页的几排可以排，暂时不在时也记着位置
    @Test func homeRemembersShelvesOfMods() {
        var layout = HomeLayout()
        let added = [HomeBlock.added(id: "mod:a.b:new", title: "新专辑")]
        #expect(layout.blocks(isInternational: false, added: added)[1] == added[0])
        layout.arrange(Array(layout.blocks(isInternational: false, added: added).reversed()))
        let place = layout.blocks(isInternational: false, added: added).firstIndex(of: added[0])
        #expect(!layout.blocks(isInternational: false).contains(added[0]))
        #expect(layout.blocks(isInternational: false, added: added).firstIndex(of: added[0]) == place)
        layout.arrange(layout.blocks(isInternational: false))
        #expect(layout.order.last == added[0].id)
        #expect(layout.blocks(isInternational: false, added: added).count == HomeBlock.standard.count + 1)
    }

    @Test func regionDecidesWhatComesFirst() {
        var content = ContentSettings()
        content.region = .mainland
        #expect(content.streamingPlatforms == [.netease, .bilibili, .youtube])
        #expect(HomeLayout().blocks(isInternational: content.isInternational).count == HomeLayout().blocks(isInternational: true).count)
        content.region = .international
        #expect(content.searchPlatforms(hasServer: true, hasMods: false) == [.youtube, .netease, .bilibili, .subsonic, .local])
        #expect(HomeLayout().blocks(isInternational: true)[1] == .shelf(.youtubePicks))
    }

    /// 每日推荐和私人漫游挨着时，宽屏并排，手机上下贴近；中间隔着别的就各占一行
    @Test func homeCardsSitTogether() {
        let daily = HomeBlock.shelf(.dailySongs)
        let wide = HomeRow.rows([.opened, daily, .roaming, .recent], isWide: true)
        #expect(wide.map(\.first) == [.opened, daily, .recent] && wide[1].beside == .roaming)
        let narrow = HomeRow.rows([.opened, daily, .roaming, .recent], isWide: false)
        #expect(narrow.map(\.isCloseToNext) == [false, true, false, false] && narrow.allSatisfy { $0.beside == nil })
        #expect(HomeRow.rows([daily, .recent, .roaming], isWide: true).allSatisfy { $0.beside == nil })
    }

    @Test(arguments: [(4, HomeGreeting.Period.midnight), (5, .morning), (11, .noon), (13, .afternoon), (18, .evening), (23, .lateEvening), (0, .midnight)])
    func greetingFollowsTheClock(hour: Int, period: HomeGreeting.Period) {
        #expect(HomeGreeting.Period(hour: hour) == period)
    }

    /// 拖动排序时，眼下看不到的平台留在原来的位置
    @Test func searchOrderKeepsHiddenPlatforms() {
        var content = ContentSettings()
        content.region = .mainland
        content.setSearchOrder([.local, .youtube, .netease, .bilibili])
        #expect(content.searchPlatforms(hasServer: true, hasMods: false) == [.local, .youtube, .netease, .bilibili, .subsonic])
        content.usesYouTube = false
        #expect(content.searchPlatforms(hasServer: false, hasMods: false) == [.local, .netease, .bilibili])
        content.setSearchOrder([.bilibili, .local, .netease])
        content.usesYouTube = true
        #expect(content.searchPlatforms(hasServer: false, hasMods: false) == [.bilibili, .youtube, .local, .netease])
        #expect(content.searchPlatforms(hasServer: false, hasMods: true).contains(.mod))
    }

    @Test func proxyAddressesAreChecked() throws {
        let route = try #require(NetworkRoute.rules.proxy(isSocks: true, host: " 10.0.0.2 ", port: "1080"))
        #expect(route.uri == "socks5://10.0.0.2:1080")
        #expect(NetworkRoute.rules.savedProxy(uri: route.uri) == route)
        #expect(NetworkRoute.rules.proxy(isSocks: false, host: "bad host", port: "80") == nil)
        #expect(NetworkRoute.rules.resolver(url: "http://dns.example/dns-query") == nil)
        #expect(NetworkRoute.rules.resolver(url: "https://dns.google/dns-query")?.title == "Google")
        #expect(NetworkRoute.rules.resolver(url: "https://dns.example/q")?.servers.isEmpty == true)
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
        let interval = try #require(song.clock.interval)
        #expect(abs(interval.lowerBound.timeIntervalSince(now) + 15) < 0.01)
        #expect(abs(interval.upperBound.timeIntervalSince(now) - 35) < 0.01)
        #expect(abs(song.date(of: 50).timeIntervalSince(now) - 10) < 0.01)
        song.isMoving = false
        #expect(song.clock.interval == nil)
        #expect(try JSONDecoder().decode(NowPlayingSnapshot.self, from: JSONEncoder().encode(song)) == song)
    }

    /// 能推算出来的不用重发，拖过进度、停下、变速才要
    @Test func theClockOnlyChangesWhenItMust() {
        let now = Date.now, clock = SongClock(position: 30, duration: 100, rate: 1, at: now, isMoving: true)
        func later(_ seconds: Double, _ position: Double, rate: Double = 1, isMoving: Bool = true) -> SongClock {
            SongClock(position: position, duration: 100, rate: rate, at: now.addingTimeInterval(seconds), isMoving: isMoving)
        }
        #expect(clock.agrees(with: later(20, 50.4)))
        #expect(!clock.agrees(with: later(20, 70)))
        #expect(!clock.agrees(with: later(20, 50, isMoving: false)))
        #expect(!clock.agrees(with: later(20, 50, rate: 2)))
        let paused = SongClock(position: 30, duration: 100, rate: 1, at: now, isMoving: false)
        #expect(paused.agrees(with: later(600, 30, isMoving: false)))
    }

    /// 签名没带共用文件夹时小组件靠它读数据
    @Test func theSharedDrawerKeepsWhatWasWritten() throws {
        let drawer = SharedDrawer(service: "test.shared.\(UUID())", group: nil), big = Data((0..<60_000).map { UInt8(truncatingIfNeeded: $0 &* 7) })
        defer { for name in SharedFiles.Name.allCases { drawer.write(nil, to: name.rawValue) } }
        #expect(drawer.read("cover.jpg") == nil)
        #expect(drawer.write(big, to: "cover.jpg"))
        drawer.write(Data("a".utf8), to: "now-playing.json")
        #expect(drawer.read("cover.jpg") == big)
        drawer.write(Data("b".utf8), to: "cover.jpg")
        #expect(drawer.read("cover.jpg") == Data("b".utf8) && drawer.read("now-playing.json") == Data("a".utf8))
        #expect(drawer.write(nil, to: "cover.jpg"))
        #expect(drawer.read("cover.jpg") == nil)
        // 本来就没有的，删了也算成
        #expect(drawer.write(nil, to: "cover.jpg"))
    }

    /// 按下小组件的按钮时，一样的那份正写到一半，后来没写进去：等的人要再写一次，不能当成写过了
    @Test func aSnapshotThatFailsHalfWayIsWrittenAgain() async {
        let gate = DispatchSemaphore(value: 0), tries = Mutex(0), redraws = Mutex([Bool]())
        let writer = SnapshotWriter { _ in
            let count = tries.withLock { $0 += 1; return $0 }
            if count == 1 { gate.wait() }
            return count > 1
        } redraw: { changesControls in redraws.withLock { $0.append(changesControls) } }
        let song = snapshot("1")
        writer.put(song)
        writer.put(song)
        gate.signal()
        await writer.finish()
        #expect(tries.withLock { $0 } == 2 && redraws.withLock { $0 } == [true])
        // 写成了就不再写
        writer.put(song)
        await writer.finish()
        #expect(tries.withLock { $0 } == 2)
    }

    /// 前一份没写进去，后一份写成了，就不用再写
    @Test func anOldFailureDoesNotRewriteTheNextSnapshot() async {
        let gate = DispatchSemaphore(value: 0), written = Mutex([String?]())
        let writer = SnapshotWriter { snapshot in
            if snapshot?.key == "1" { gate.wait() }
            written.withLock { $0.append(snapshot?.key) }
            return snapshot?.key != "1"
        } redraw: { _ in }
        writer.put(snapshot("1"))
        writer.put(snapshot("2"))
        gate.signal()
        await writer.finish()
        await writer.finish()
        #expect(written.withLock { $0 } == ["1", "2"])
    }

    /// 等着写完时，前一份刚失败又来了新的一份，那一份也要等到
    @Test func finishingWaitsForASnapshotThatCameInBetween() async {
        let gate = DispatchSemaphore(value: 0), written = Mutex([String?]())
        let writer = SnapshotWriter { snapshot in
            if snapshot?.key == "1" { gate.wait() } else { Thread.sleep(forTimeInterval: 0.2) }
            written.withLock { $0.append(snapshot?.key) }
            return snapshot?.key != "1"
        } redraw: { _ in }
        writer.put(snapshot("1"))
        let end = Task {
            await writer.finish()
            return written.withLock { $0 }
        }
        await Task.yield()
        gate.signal()
        // 占住主线程，让“没写进去”和“都写完了”先排好，新的一份正好排在它们后面
        holdMainThread()
        DispatchQueue.main.async { writer.put(self.snapshot("2")) }
        #expect(await end.value == ["1", "2"])
    }

    private func holdMainThread() { Thread.sleep(forTimeInterval: 0.2) }

    private func snapshot(_ key: String) -> NowPlayingSnapshot {
        NowPlayingSnapshot(key: key, title: "歌", artist: "歌手", isPlaying: false, isMoving: false, isFavorite: false, position: 3, duration: 100, rate: 1, at: .now, hasCover: false)
    }

    /// 听歌和回到应用同时去读时，先开始的后读完，不能盖掉新的；新的那次没读出来的几样，旧的照样能用
    @Test func aLateReadDoesNotReplaceANewerOne() {
        var reads = ReadOrder<OwnHome.Mine>(), mine = OwnHome.Mine()
        func group(_ name: String) -> [ListenedGroup] { [ListenedGroup(name: name, artist: "", coverUrl: nil, heardMs: 1, playCount: 1, songCount: 1)] }
        let song = Song(
            platform: .local, id: "1", title: "歌", artist: "歌手", album: "", durationMs: 1_000, coverUrl: nil, artists: [], albumId: nil,
            partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
        )
        let first = reads.start(), second = reads.start()
        reads.put(group("新"), at: \.artists, of: &mine, from: second)
        reads.put(nil, at: \.recent, of: &mine, from: second)
        reads.put(group("旧"), at: \.artists, of: &mine, from: first)
        reads.put([song], at: \.recent, of: &mine, from: first)
        #expect(mine.artists == group("新") && mine.recent == [song])
        #expect(!reads.isLatest(first) && reads.isLatest(second))
        // 同一次读的可以分几回交
        reads.put(group("更新"), at: \.artists, of: &mine, from: second)
        #expect(mine.artists == group("更新"))
    }

    /// 换到没有封面的歌，或者有一张没写进去，桌面和灵动岛上都不能还是上一首的图
    @Test func outsideCoversBelongToOneSong() async throws {
        let shelf = Shelf(), covers = OutsideCovers { shelf.write($0, to: $1) }, names: Set = [SharedFiles.Name.cover, .smallCover, .backdrop]
        let image = UIGraphicsImageRenderer(size: CGSize(width: 16, height: 9)).image { $0.fill(CGRect(x: 0, y: 0, width: 16, height: 9)) }
        let picture = (artwork: image, backdrop: try #require(image.cgImage))
        func put(_ picture: OutsideCovers.Picture?) async -> Bool { await withCheckedContinuation { done in covers.put(picture) { done.resume(returning: $0) } } }
        for name in names {
            #expect(await put(picture) && shelf.names == names)
            shelf.refuse(name)
            #expect(await !put(picture) && shelf.names.isEmpty)
            shelf.refuse(nil)
        }
        #expect(await put(picture) && shelf.names == names)
        #expect(await !put(nil) && shelf.names.isEmpty)
        // 前一首的正写到一半，换到了没有封面的歌
        let before = shelf.count
        shelf.isHeld.store(true, ordering: .relaxed)
        covers.put(picture) { _ in Issue.record("已经换歌了") }
        for _ in 0..<500 where shelf.names.isEmpty { try await Task.sleep(for: .milliseconds(10)) }
        #expect(shelf.names == [.cover])
        let isKept = await withCheckedContinuation { done in
            covers.put(nil) { done.resume(returning: $0) }
            shelf.gate.signal()
        }
        // 前一首的三张也都写完了再看，后写的不能把它们又放回来
        for _ in 0..<500 where shelf.count < before + 6 { try await Task.sleep(for: .milliseconds(10)) }
        #expect(!isKept && shelf.count == before + 6 && shelf.names.isEmpty)
    }

    /// 代替共用文件夹
    private nonisolated final class Shelf: Sendable {
        private let files = Mutex((data: [SharedFiles.Name: Data](), refused: SharedFiles.Name?.none, count: 0))
        /// 下一次写完先停住，等放行
        let isHeld = Atomic(false), gate = DispatchSemaphore(value: 0)

        var names: Set<SharedFiles.Name> { files.withLock { Set($0.data.keys) } }
        var count: Int { files.withLock { $0.count } }
        func refuse(_ name: SharedFiles.Name?) { files.withLock { $0.refused = name } }

        func write(_ data: Data?, to name: SharedFiles.Name) -> Bool {
            let isWritten = files.withLock { files in
                files.count += 1
                if data != nil, name == files.refused { return false }
                files.data[name] = data
                return true
            }
            if isHeld.exchange(false, ordering: .relaxed) { _ = gate.wait(timeout: .now() + 10) }
            return isWritten
        }
    }

    /// 刚开机没解锁时钥匙串只是暂时打不开，不能一直当成没有
    @Test func aLockedDrawerIsTriedAgain() {
        var search = SharedDrawer.Search.notNow, tries = 0
        func get(_ status: OSStatus) -> SharedDrawer.Search {
            search.get {
                tries += 1
                return status == errSecSuccess ? .found(SharedDrawer(group: nil)) : .init(status)
            }
        }
        if case .notNow = get(errSecInteractionNotAllowed) {} else { Issue.record("没解锁只是暂时的") }
        if case .found = get(errSecSuccess) {} else { Issue.record("解锁以后要能找到") }
        if case .found = get(errSecMissingEntitlement) {} else { Issue.record("找到了就不用再找") }
        #expect(tries == 2)
        search = .notNow
        for _ in 0..<2 { if case .refused = get(errSecMissingEntitlement) {} else { Issue.record("签名不让用，再试也没用") } }
        #expect(tries == 3)
    }

    /// 上个版本开着的歌词卡片没有后来加的几项，也要读得出来，不然收不掉
    @Test func olderLyricCardsCanStillBeRead() throws {
        let old = Data(#"{"title":"a","artist":"b","isPlaying":true,"cover":3}"#.utf8)
        let state = try JSONDecoder().decode(LyricActivityAttributes.ContentState.self, from: old)
        #expect(state.clock == nil && state.isFavorite == nil && state.cover == 3)
    }

    /// 每一类只算一次，加起来就是文件夹里的全部
    @Test func storageIsCountedOnce() async throws {
        let root = URL.temporaryDirectory.appending(path: "storage-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root) }
        let documents = root.appending(path: "documents"), support = root.appending(path: "support"), downloads = documents.appending(path: "NeriPlayer")
        for (folder, name, size) in [(downloads, "a.flac", 40), (documents, "b.mp3", 20), (support, "library.db", 30), (support.appending(path: "vocal/deep"), "w.bin", 50), (support, "traffic.json", 1)] {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try Data(count: size << 10).write(to: folder.appending(path: name))
        }
        let usage = await StorageUsage.measure(caches: [], documents: documents, support: support, downloads: downloads)
        #expect(usage.bytes == StorageUsage.bytes(at: documents) + StorageUsage.bytes(at: support))
        #expect(usage.groups[1].items.map { $0.bytes > 0 } == [true, true, false])
        #expect(usage.groups[2].items.count == 3)
        #expect(StorageUsage.bytes(at: root.appending(path: "missing")) == 0)
    }
}
