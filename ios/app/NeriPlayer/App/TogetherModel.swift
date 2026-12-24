import NeriCore
import Observation
import SwiftUI

/// 一起听在界面侧的状态：房间、邀请和正在进行的动作
@Observable
final class TogetherModel {
    enum Work { case creating, joining, refreshing }

    /// 在房间里时才有
    private(set) var room: TogetherState?
    private(set) var profile: TogetherProfile?
    private(set) var work: Work?
    /// 从链接打开、等人点头的邀请
    var invite: TogetherInvite?
    /// 上一次没成功的原因，留在面板里，提示一闪而过看不清
    private(set) var failure: LocalizedStringResource?

    @ObservationIgnored private let core: ListenTogether
    @ObservationIgnored private var subscriptions: [NeriCore.Subscription] = []
    @ObservationIgnored var onNotice: ((LocalizedStringResource, String) -> Void)?

    init(core: ListenTogether) {
        self.core = core
        subscriptions = [
            core.observe { [weak self] state in MainActor.assumeIsolated { self?.changed(state) } },
            core.observeNotices { [weak self] token in MainActor.assumeIsolated { self?.onNotice?(Self.text(token), Self.symbol(token)) } }
        ]
    }

    var isActive: Bool { room != nil }

    private func changed(_ state: TogetherState) {
        withAnimation(Motion.gentle) { room = state.isActive ? state : nil }
        if state.isActive { failure = nil }
    }

    func loadProfile() async { profile = try? await core.profile() }

    // MARK: 进出房间

    func create() async { await run(.creating) { try await self.core.create() } }

    func join(_ invite: TogetherInvite) async {
        if await run(.joining, { try await self.core.join(invite: invite) }) { withAnimation(Motion.gentle) { self.invite = nil } }
    }

    /// 粘贴进来的整段文字；认不出邀请时给出原因
    func read(_ text: String) {
        guard let found = core.readInvite(text: text) else {
            failure = "请输入有效的一起听邀请信息"
            return
        }
        failure = nil
        withAnimation(Motion.gentle) { invite = found }
    }

    func refresh() async { await run(.refreshing) { try await self.core.refresh() } }

    func leave() { core.leave() }

    func change(_ rules: TogetherRules) async {
        await run(nil) { try await self.core.changeRules(rules: rules) }
        await loadProfile()
    }

    // MARK: 名字、服务器和身份

    /// 返回 nil 表示改好了
    func rename(_ name: String) async -> LocalizedStringResource? {
        guard name.trimmed != profile?.nickname else { return nil }
        return await saving { try await self.core.rename(nickname: name) }
    }

    func use(server: String) async -> LocalizedStringResource? { await saving { try await self.core.useServer(address: server) } }

    func check(server: String) async -> LocalizedStringResource? { await saving { try await self.core.checkServer(address: server) } }

    func resetIdentity() async throws { try await core.resetIdentity() }

    private func saving(_ action: () async throws -> String?) async -> LocalizedStringResource? {
        do {
            let problem = try await action()
            await loadProfile()
            return problem.map(Self.text)
        } catch { return error.kind.text }
    }

    @discardableResult
    private func run(_ kind: Work?, _ action: () async throws -> String?) async -> Bool {
        guard work == nil else { return false }
        withAnimation(Motion.snappy) { (work, failure) = (kind, nil) }
        defer { withAnimation(Motion.snappy) { work = nil } }
        do {
            let problem = try await action()
            withAnimation(Motion.snappy) { failure = problem.map(Self.text) }
            return problem == nil
        } catch {
            if !error.isCancellation { withAnimation(Motion.snappy) { failure = error.kind.text } }
            return false
        }
    }

    // MARK: 应用和网络

    func networkChanged(online: Bool) { core.onNetworkChanged(isOnline: online) }

    func sceneChanged(_ phase: ScenePhase) {
        if phase == .active { core.onForeground() }
        if phase == .background { core.onBackground() }
    }

    // MARK: 核心给的代码翻译成人话

    static func text(_ token: String) -> LocalizedStringResource {
        guard token.hasPrefix("@") else { return "一起听出了点问题：\(token)" }
        let parts = token.dropFirst().split(separator: "|").map(String.init)
        let first = parts.dropFirst().first ?? "", second = parts.dropFirst(2).first ?? ""
        return switch parts.first ?? "" {
        case "notice_member_joined": "\(first) 加入了房间"
        case "notice_member_left": "\(first) 离开了房间"
        case "notice_controller_offline": "房主掉线了，房间会保留 \(first) 分钟"
        case "notice_controller_reconnected": "房主已重连，同步已恢复"
        case "notice_controller_left": "房主已离开，房间已结束"
        case "notice_room_closed": "房间已经关闭"
        case "controller_offline": "房主当前离线，请等待重连后再试"
        case "controller_offline_link": "房主已离线，无法获取播放链接"
        case "member_control_disabled": "房主没有开放听众操作"
        case "local_playback_blocked": "一起听时不能放本地或自建服务器里的歌，朋友那边听不到"
        case "current_track_missing": "先放一首歌，再开房间"
        case "current_track_not_shareable": "本地和自建服务器里的歌不能一起听，请换一首在线歌曲"
        case "current_track_unavailable": "正在放的歌不在播放队列里，请重新放一次"
        case "unauthorized": "房间凭证已失效，请重新加入一起听"
        case "room_not_found": "房间不存在或已失效，无法继续加入"
        case "reconnecting": "一起听连接暂时中断，正在重连"
        case "rejoining": "一起听连接已失效，正在重新加入房间"
        case "reconnect_exhausted": "一起听长时间无法连上服务器，已退出房间"
        case "server_invalid_address": "服务器地址要以 https:// 或 http:// 开头，请检查一下"
        case "server_invalid_response": "这个地址有回应，但不像是一起听的服务器"
        case "server_unreachable", "not_connected": "连不上一起听服务器，请稍后再试"
        case "nickname_length": "名字需要 \(first) 到 \(second) 个字"
        case "nickname_chars": "名字只能用汉字、字母和数字"
        case "room_id_length", "room_id_chars", "join_secret_required", "join_secret_length": "这份邀请不完整，请让朋友重新发一次"
        default: "操作没有成功，请稍后再试"
        }
    }

    private static func symbol(_ token: String) -> String {
        if token.hasPrefix("@notice_member_joined") { return "person.badge.plus" }
        if token.hasPrefix("@notice_member_left") || token.hasPrefix("@notice_controller_left") { return "person.badge.minus" }
        if token.hasPrefix("@notice_controller_reconnected") { return "checkmark" }
        return token.hasPrefix("@member_control") || token.hasPrefix("@local_playback") ? "hand.raised" : "wifi.exclamationmark"
    }
}
