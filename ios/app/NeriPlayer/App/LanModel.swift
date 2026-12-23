import NeriCore
import Observation
import SwiftUI
import UIKit

/// 局域网一起听在界面侧的状态
@Observable
final class LanModel {
    private(set) var state: LanState
    private(set) var nearby: [LanNearbyRoom] = []
    /// 别人看到的名字，读出来之前为空
    private(set) var savedName: String?

    @ObservationIgnored private let core: LanTogether
    @ObservationIgnored private let platform: RoomPlatform
    @ObservationIgnored private var subscriptions: [NeriCore.Subscription] = []
    @ObservationIgnored private var isInBackground = false
    @ObservationIgnored private var stay = UIBackgroundTaskIdentifier.invalid
    @ObservationIgnored private var leaving: Task<Void, Never>?
    @ObservationIgnored private var isSearching = false
    /// 自己点了离开，状态还没变过来
    @ObservationIgnored private var isLeaving = false
    @ObservationIgnored var onNotice: ((LocalizedStringResource, String) -> Void)?
    /// 房主给的歌词换了一份
    @ObservationIgnored var onLyricsChanged: (() -> Void)?

    /// 这台设备真的在出声
    @ObservationIgnored private let isAudible: () -> Bool

    init(core: LanTogether, platform: RoomPlatform, player: PlayerModel) {
        (self.core, self.platform) = (core, platform)
        isAudible = { player.isAdvancing }
        state = core.current
        core.attach(platform: platform)
        subscriptions = [core.observe { [weak self] state in MainActor.assumeIsolated { self?.changed(state) } }]
        player.trackObservers.append { [weak self] in self?.stayAwake() }
    }

    var isActive: Bool { state.isActive }

    private func changed(_ next: LanState) {
        let before = state
        guard next != before else { return }
        withAnimation(Motion.gentle) { state = next }
        if let problem = next.problem, problem != before.problem, problem != "LOADING" { onNotice?(Self.text(problem), Self.symbol(problem)) }
        // 自己没点离开、也没出错，就是房主关掉了
        if before.isActive, !before.isHost, !next.isActive, next.problem == nil, !isLeaving { onNotice?("房主关闭了房间", "wifi.slash") }
        if !next.isActive { isLeaving = false }
        if next.lyricsVersion != before.lyricsVersion { onLyricsChanged?() }
        stayAwake()
    }

    // MARK: 进出房间

    func load() async { savedName = (try? await core.load()) ?? savedName }

    /// 开着这一页才找，一直找费电
    func search() async {
        if subscriptions.count < 2 {
            subscriptions.append(core.observeNearby { [weak self] rooms in MainActor.assumeIsolated { withAnimation(Motion.gentle) { self?.nearby = rooms } } })
        }
        isSearching = true
        core.search()
        while !Task.isCancelled { try? await Task.sleep(for: .seconds(3600)) }
        isSearching = false
        core.stopSearching()
    }

    func rename(_ name: String) {
        savedName = name
        core.rename(name: name)
    }

    func host(as name: String) { core.host(name: name) }
    func join(_ room: LanNearbyRoom, as name: String) { core.join(room: room, name: name) }
    func join(address: String, as name: String) { core.join(address: address, name: name) }

    func leave() {
        isLeaving = state.isActive
        core.leave()
    }

    // MARK: 在房间里

    func togglePlay() { core.togglePlay() }
    func sync() { core.sync() }
    func setVolume(_ value: Float) { core.setVolume(volume: value) }
    func setVolume(_ value: Float, of person: LanPerson) { core.setVolume(volume: value, personId: person.id) }
    func nudge(by milliseconds: Int) { core.nudge(deltaMs: Int32(milliseconds)) }
    func change(_ rules: LanRules) { core.changeRules(rules: rules) }

    // MARK: 后台

    func sceneChanged(_ phase: ScenePhase) {
        guard phase != .inactive else { return }
        isInBackground = phase == .background
        // 在后台待久了系统会断掉搜索，回来接着找；还在找的话再叫一次没有影响
        if !isInBackground, isSearching { core.search() }
        stayAwake()
    }

    /// 退出的消息发到每个人手里要一两秒，得在系统收走时间之前留出来
    private static let farewell: TimeInterval = 6

    /// 在后台有声音时系统不会动我们；一暂停就只剩半分钟左右。先向系统要这段时间，还等不到继续就好好退出，不让大家等一台没反应的设备
    private func stayAwake() {
        let needsTime = isInBackground && state.isActive && !isAudible()
        if needsTime, stay == .invalid {
            stay = UIApplication.shared.beginBackgroundTask(withName: "lan-room") { [weak self] in
                MainActor.assumeIsolated {
                    self?.core.onSuspending()
                    self?.release()
                }
            }
            leaving = Task { [weak self] in
                while !Task.isCancelled {
                    let left = UIApplication.shared.backgroundTimeRemaining - Self.farewell
                    guard left > 0 else {
                        // 真的退出来以后，状态一变就会把时间还给系统
                        self?.core.onSuspending()
                        return
                    }
                    try? await Task.sleep(for: .seconds(min(left, 5)))
                }
            }
        } else if !needsTime { release() }
    }

    private func release() {
        leaving?.cancel()
        leaving = nil
        guard stay != .invalid else { return }
        UIApplication.shared.endBackgroundTask(stay)
        stay = .invalid
    }

    // MARK: 出了什么问题

    static func text(_ code: String) -> LocalizedStringResource {
        switch code {
        case "SOURCE_CHANGED": "原文件已变更或不可读取，请重新选择歌曲。"
        case "LOCAL_READ", "LOCAL_STORAGE", "LOCAL_COVER", "METADATA_LIMIT": "无法读取本地歌曲或附属信息，请检查文件权限和可用空间。"
        case "LOCAL_TRANSFER": "传歌的时候断了，检查一下 Wi-Fi 再试"
        case "MEMORY_LIMIT": "这首歌太大，分享不了，换一首短一点的"
        case "QUEUE_LIMIT": "播放队列过大，请减少曲目后重试"
        case "AUDIO_FORMAT": "放不了这种格式，请房主换个音源"
        case "AUDIO_NOT_SEEKABLE": "当前音源无法跳转到指定进度"
        case "AUDIO_SUSPENDED": "本机音频已中断，点「重新同步」可再次跟随房间播放。"
        case "AUDIO_ENGINE", "CLOCK": "声音被打断了，重新加入就能接着听"
        case "LOAD_TIMEOUT": "这首歌太久没准备好，没有开始放。再试一次，或者换一首"
        case "FULL_AUDIO_REQUIRED": "房主那边只拿到试听片段，没法一起放"
        case "AUDIO_DURATION": "音频长度和这首歌对不上，请房主检查一下音源"
        case "AUDIO_CONTENT": "房间换了音源，点一下“重新同步”"
        case "SOURCE": "房主那边打不开这首歌，检查一下再试"
        case "QUEUE_SOURCE": "队列包含无法共享的歌曲，请重新选歌"
        case "DENIED": "房主没有开放这项操作"
        case "LOADING": "正在缓冲房间音频，稍后将重新同步"
        case "CLOUD_ACTIVE": "先离开远程房间，才能用同一个 Wi-Fi 一起听"
        case "NAME": "请输入 1–24 字的昵称"
        case "ADDRESS": "地址不对，照着房主屏幕上的填"
        case "DISCOVERY": "自动发现不可用，可使用手动加入"
        case "BACKGROUND": "在后台暂停太久，已经离开房间"
        case "SERVICE_STOPPED": "播放停止了，房间也跟着结束了"
        case "VERSION", "INVALID", "STALE", "UNSUPPORTED": "两边的版本对不上，都更新到最新版再试"
        default: "连不上。看看是不是同一个 Wi-Fi，房主还在不在"
        }
    }

    private static func symbol(_ code: String) -> String {
        switch code {
        case "DENIED": "hand.raised"
        case "AUDIO_SUSPENDED", "BACKGROUND": "pause.circle"
        default: "exclamationmark.triangle"
        }
    }
}
