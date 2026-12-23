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
        core.search()
        while !Task.isCancelled { try? await Task.sleep(for: .seconds(3600)) }
        core.stopSearching()
    }

    func rename(_ name: String) {
        savedName = name
        core.rename(name: name)
    }

    func host(as name: String) { core.host(name: name) }
    func join(_ room: LanNearbyRoom, as name: String) { core.join(room: room, name: name) }
    func join(address: String, as name: String) { core.join(address: address, name: name) }
    func leave() { core.leave() }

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
        stayAwake()
    }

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
        } else if !needsTime { release() }
    }

    private func release() {
        guard stay != .invalid else { return }
        UIApplication.shared.endBackgroundTask(stay)
        stay = .invalid
    }

    // MARK: 出了什么问题

    static func text(_ code: String) -> LocalizedStringResource {
        switch code {
        case "SOURCE_CHANGED": "原文件已变更或不可读取，请重新选择歌曲。"
        case "LOCAL_READ", "LOCAL_STORAGE", "LOCAL_COVER", "METADATA_LIMIT": "无法读取本地歌曲或附属信息，请检查文件权限和可用空间。"
        case "LOCAL_TRANSFER": "音频传输中断，请检查与主控的局域网连接后重试"
        case "MEMORY_LIMIT": "音源超过一起听的缓存上限，请选择较短的歌曲"
        case "QUEUE_LIMIT": "播放队列过大，请减少曲目后重试"
        case "AUDIO_FORMAT": "播放器无法读取这个音频格式，请在主控选择其他音源"
        case "AUDIO_NOT_SEEKABLE": "当前音源无法跳转到指定进度"
        case "AUDIO_SUSPENDED": "本机音频已中断，点「重新同步」可再次跟随房间播放。"
        case "AUDIO_ENGINE", "CLOCK": "音频引擎已中断，会话已暂停，请重新加入"
        case "LOAD_TIMEOUT": "音源准备超时，未开始播放。请重试或选择其他歌曲"
        case "FULL_AUDIO_REQUIRED": "主控未取得完整音源，无法同步播放试听片段"
        case "AUDIO_DURATION": "音源时长与歌曲信息不一致，请在主控检查音源"
        case "AUDIO_CONTENT": "房间音源已更新，请重新同步"
        case "SOURCE": "主控未能打开这首歌，请在主控检查音源后重试"
        case "QUEUE_SOURCE": "队列包含无法共享的歌曲，请重新选歌"
        case "DENIED": "主控尚未允许这项操作"
        case "LOADING": "正在缓冲房间音频，稍后将重新同步"
        case "CLOUD_ACTIVE": "请先离开云端一起听房间"
        case "NAME": "请输入 1–24 字的昵称"
        case "ADDRESS": "请输入有效的主控地址与端口"
        case "DISCOVERY": "自动发现不可用，可使用手动加入"
        case "BACKGROUND": "应用在后台暂停太久，已离开局域网房间"
        case "SERVICE_STOPPED": "播放服务已停止，局域网会话已结束"
        case "VERSION", "INVALID", "STALE", "UNSUPPORTED": "操作无效或双方协议版本不一致"
        default: "连接不可用，请检查同一网络和主控状态"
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
