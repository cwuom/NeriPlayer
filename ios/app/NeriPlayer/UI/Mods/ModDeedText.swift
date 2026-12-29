import NeriCore
import SwiftUI

extension ModDeed: @retroactive @unchecked Sendable {}
extension ModDeed: @retroactive Identifiable {}
extension ModActivity: @retroactive @unchecked Sendable {}
extension ModMuted: @retroactive @unchecked Sendable {}

/// 把模组做过的一件事说成平常话。知道对着什么做的时候用后一种说法
struct ModDeedText {
    typealias Named = (String) -> LocalizedStringResource
    typealias Title = (plain: LocalizedStringResource, named: Named?)

    /// 应用自己认识的几十种。这里没有的用接口大全里的说明，所以那边新增接口时这里也看得懂
    private static let titles: [String: Title] = [
        "http.fetch": ("联网", { "连接 \($0)" }),
        "http.redirect": ("联网", { "被转到 \($0)" }),
        "media": ("联网", { "从 \($0) 取歌曲或封面" }),
        "host": ("联网", { "第一次连接 \($0)" }),
        "library.add": ("往歌单加歌", { "往「\($0)」加歌" }),
        "library.remove": ("从歌单移出歌", { "从「\($0)」移出歌" }),
        "library.create": ("新建歌单", { "新建歌单「\($0)」" }),
        "library.songs": ("读取歌单里的歌", { "读取「\($0)」里的歌" }),
        "library.playlists": ("读取歌单列表", nil),
        "library.setFavorite": ("收藏歌曲", { "收藏「\($0)」" }),
        "library.isFavorite": ("查看是否收藏", { "查看是否收藏了「\($0)」" }),
        "platform.add": ("往歌单加歌", { "往「\($0)」加歌" }),
        "platform.remove": ("从歌单移出歌", { "从「\($0)」移出歌" }),
        "platform.create": ("新建歌单", { "新建歌单「\($0)」" }),
        "platform.songs": ("读取歌单里的歌", { "读取「\($0)」里的歌" }),
        "platform.playlists": ("读取歌单列表", nil),
        "platform.setLiked": ("喜欢歌曲", { "喜欢「\($0)」" }),
        "platform.list": ("查看登录了哪些平台", nil),
        "platform.search": ("在平台上搜歌", nil),
        "platform.match": ("在平台上找同一首歌", { "在平台上找「\($0)」" }),
        "songs.closest": ("挑出最像的一首歌", nil),
        "player.current": ("查看正在播放的歌", nil),
        "player.queue": ("查看播放队列", nil),
        "player.lyrics": ("查看正在播放的歌词", nil),
        "storage.get": ("读取自己保存的数据", nil),
        "storage.set": ("保存数据", nil),
        "storage.remove": ("删除自己保存的数据", nil),
        "storage.keys": ("查看自己存了哪些数据", nil),
        "account.session": ("读取自己音源的登录信息", nil),
        "account.save": ("更新自己音源的登录信息", nil),
        "account.state": ("查看自己音源的登录状态", nil),
        "account.expire": ("发现登录已过期", nil),
        "ui.toast": ("显示一行提示", nil),
        "ui.snackbar": ("显示一行提示", nil),
        "ui.homeSections": ("查看首页有哪些部分", nil),
        "ui.dialog": ("打开弹窗", nil),
        "ui.copy": ("复制文字", nil),
        "ui.open": ("打开网页", { "打开 \($0) 的网页" }),
        "ui.share": ("打开分享面板", nil),
        "source.search": ("用它的音源搜歌", nil),
        "source.url": ("向它要播放地址", { "向它要「\($0)」的播放地址" }),
        "source.lyric": ("向它要歌词", { "向它要「\($0)」的歌词" }),
        "source.like": ("喜欢歌曲", { "喜欢「\($0)」" }),
        "server.request": ("有程序访问了它的端口", nil),
        "app.installed": ("安装", { "安装 \($0) 版" }),
        "app.updated": ("更新", { "更新到 \($0) 版" }),
        "app.enabled": ("你打开了它", nil),
        "app.disabled": ("你关闭了它", nil),
        "app.halted": ("一再出错，已停下", nil),
        "app.signedIn": ("你登录了它的音源", nil),
        "app.signedOut": ("你退出了它的音源", nil)
    ]

    /// 开关类的操作关掉时的说法
    private static let undone: [String: Title] = [
        "library.setFavorite": ("取消收藏", { "取消收藏「\($0)」" }),
        "platform.setLiked": ("取消喜欢", { "取消喜欢「\($0)」" }),
        "source.like": ("取消喜欢", { "取消喜欢「\($0)」" })
    ]

    private static func right(_ id: String?) -> String? { id.flatMap(ModRightText.init(rawValue:)).map { String(localized: $0.title) } }

    // MARK: 做了什么

    static func title(_ deed: ModDeed) -> String {
        switch deed.name {
        case "app.granted": return String(localized: "你允许了「\(right(deed.right) ?? "")」")
        case "app.revoked": return String(localized: "你关掉了「\(right(deed.right) ?? "")」")
        default: break
        }
        if let own = own(deed.name, title: deed.title) { return own }
        if let known = (deed.isOn?.boolValue == false ? undone[deed.name] : nil) ?? titles[deed.name] {
            if let subject = deed.subject, let named = known.named { return String(localized: named(subject)) }
            return String(localized: known.plain)
        }
        if let about = deed.about { return deed.kind == .event ? String(localized: "通知它：\(about)") : about }
        return right(deed.right) ?? String(localized: "使用应用的功能")
    }

    /// 模组自己起过名字的：菜单、按钮和定时任务
    private static func own(_ name: String, title: String?) -> String? {
        if let title {
            if name.hasPrefix("menu.") { return String(localized: "菜单「\(title)」") }
            if name.hasPrefix("button.") { return String(localized: "按钮「\(title)」") }
            if name.hasPrefix("task.") { return String(localized: "定时任务「\(title)」") }
        }
        guard titles[name] == nil else { return nil }
        if name.hasPrefix("source.login") { return String(localized: "登录它的音源") }
        if name.hasPrefix("source.") || name.hasPrefix("lx.") { return String(localized: "使用它的音源") }
        return nil
    }

    /// 起因只存了名字，歌名这些看它自己那一条
    static func cause(_ deed: ModDeed) -> String? {
        guard let name = deed.cause else { return nil }
        return own(name, title: deed.causeTitle) ?? titles[name].map { String(localized: $0.plain) } ?? deed.causeAbout ?? String(localized: "使用应用的功能")
    }

    // MARK: 什么时候，多少，多久

    /// 标题下面的一行
    static func detail(_ deed: ModDeed) -> String {
        let title = title(deed)
        var parts = [time(deed, exact: false)]
        if let subject = deed.subject, !title.contains(subject) { parts.append(subject) }
        if let place = deed.place { parts.append(modPlatformName(place)) }
        if deed.songs > 0, deed.kind != .app { parts.append(String(localized: "\(Int(deed.songs)) 首")) }
        // 几毫秒的都一样快，一列数字反而看不出哪个慢
        if deed.count == 1, deed.tookMicros >= 100_000 { parts.append(took(deed.tookMicros)) }
        if let cause = cause(deed) { parts.append(String(localized: "起因：\(cause)")) }
        return parts.joined(separator: " · ")
    }

    static func time(_ deed: ModDeed, exact: Bool) -> String {
        let style: Date.FormatStyle = exact ? .dateTime.hour().minute().second() : .dateTime.hour().minute()
        let since = date(deed.sinceMs).formatted(style), until = date(deed.untilMs).formatted(style)
        return since == until ? since : "\(since) – \(until)"
    }

    static func date(_ millis: Int64) -> Date { Date(timeIntervalSince1970: Double(millis) / 1000) }

    private static func took(_ micros: Int64) -> String {
        switch micros {
        case ..<1_000: String(localized: "不到 1 毫秒")
        case ..<1_000_000: String(localized: "\(String(micros / 1_000)) 毫秒")
        default: String(localized: "\((Double(micros) / 1_000_000).formatted(.number.precision(.fractionLength(1)))) 秒")
        }
    }

    static func day(_ date: Date) -> String {
        if Calendar.current.isDateInToday(date) { return String(localized: "今天") }
        if Calendar.current.isDateInYesterday(date) { return String(localized: "昨天") }
        return date.formatted(date: .long, time: .omitted)
    }

    // MARK: 结果

    /// 顺利做完的不用说
    static func result(_ deed: ModDeed) -> LocalizedStringResource? {
        switch deed.result {
        case .refused: "被拒绝"
        case .failed: "没有成功"
        case .cancelled: "已取消"
        default: nil
        }
    }

    static func problem(_ deed: ModDeed) -> String? {
        guard let problem = deed.problem else {
            return deed.result == .refused ? String(localized: "没有「\(right(deed.right) ?? deed.right ?? "")」权限") : nil
        }
        let parts = problem.split(separator: ":", maxSplits: 1).map(String.init), detail = parts.count > 1 ? parts[1] : ""
        return switch parts.first {
        case "@status": String(localized: "网站返回 \(detail)")
        case "@script": detail.isEmpty ? String(localized: "脚本出错") : String(localized: "脚本第 \(detail) 行出错")
        case "@timeout": String(localized: "等了太久没有回应")
        case "@host": String(localized: "找不到这个网站")
        case "@connect": String(localized: "连接不上")
        case "@secure": String(localized: "安全连接没有建立")
        case "@arguments": String(localized: "脚本给的内容不对")
        case "@declined": String(localized: "你没有同意")
        case "@unasked": String(localized: "你没有点过它，它不能自己做")
        case "@outside": String(localized: "这个网站不在它说明过的名单里")
        default: problem
        }
    }

    // MARK: 点开以后

    static func fields(_ deed: ModDeed) -> [(label: LocalizedStringResource, value: String)] {
        var fields: [(LocalizedStringResource, String)] = [("时间", time(deed, exact: true))]
        if deed.kind != .app, deed.kind != .host {
            fields.append(("结果", [String(localized: result(deed) ?? "完成"), problem(deed)].compactMap(\.self).joined(separator: " · ")))
            if deed.tookMicros > 0 {
                let whole = took(deed.tookMicros)
                fields.append(("用时", deed.count == 1 ? whole : String(localized: "平均 \(took(deed.tookMicros / Int64(deed.count)))，一共 \(whole)")))
            }
        }
        if let place = deed.place { fields.append(("平台", modPlatformName(place))) }
        if let right = right(deed.right) { fields.append(("用到的权限", right)) }
        if let cause = cause(deed) { fields.append(("起因", cause)) }
        fields.append(("接口名称", deed.name))
        return fields
    }

    static func symbol(_ deed: ModDeed) -> String {
        switch deed.kind {
        case .event: "megaphone"
        case .host: "globe"
        case .media: "music.note"
        default: deed.right.flatMap(ModRightText.init(rawValue:))?.symbol ?? (deed.kind == .app ? "switch.2" : deed.kind == .call ? "arrow.turn.down.right" : "puzzlepiece.extension")
        }
    }

    /// 搜索时看得见的字都算，技术名称也算
    static func matches(_ deed: ModDeed, _ query: String) -> Bool {
        let query = query.trimmed
        return query.isEmpty || [title(deed), detail(deed), problem(deed), result(deed).map { String(localized: $0) }, deed.name, right(deed.right)].contains { $0?.localizedCaseInsensitiveContains(query) == true }
    }

    /// 复制和分享用的文字，和屏幕上看到的一样，再加上技术名称
    static func share(_ mod: ModInfo, _ deeds: [ModDeed]) -> String {
        var lines = ["\(mod.name) \(mod.version) · \(String(localized: "执行轨迹"))"], shown = ""
        for deed in deeds {
            let day = day(date(deed.untilMs))
            if day != shown { lines += ["", day] }
            shown = day
            let count = deed.count > 1 ? "×\(deed.count)" : nil
            lines.append([title(deed), count, result(deed).map { String(localized: $0) }, problem(deed), detail(deed), deed.name].compactMap(\.self).joined(separator: " | "))
        }
        return lines.joined(separator: "\n")
    }
}
