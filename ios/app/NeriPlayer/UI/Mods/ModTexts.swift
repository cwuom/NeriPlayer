import NeriCore
import SwiftUI

/// 每项权限叫什么、意味着什么，编号和安卓一样
enum ModRightText: String, CaseIterable {
    case network, networkLan = "network.lan", storage, source, account, playerRead = "player.read", playerControl = "player.control"
    case playbackModify = "playback.modify", lyricsModify = "lyrics.modify", searchModify = "search.modify", listsModify = "lists.modify"
    case metadataModify = "metadata.modify", downloads, libraryRead = "library.read", libraryWrite = "library.write"
    case platformRead = "platform.read", platformWrite = "platform.write", server, serverLan = "server.lan", menu = "ui.menu", toast = "ui.toast"
    case dialog = "ui.dialog", share = "ui.share", background = "ui.background", effect = "ui.effect", icon = "ui.icon", theme = "ui.theme", text = "ui.text"
    case audioEffects = "audio.effects", audioRead = "audio.read", historyRead = "history.read", downloadsRead = "downloads.read"
    case downloadsWrite = "downloads.write", vibrate = "ui.vibrate", volume = "player.volume", device = "device.state", historyModify = "history.modify"
    case gesture = "ui.gesture", sound = "ui.sound", page = "ui.page", bar = "ui.bar", home = "ui.home"

    var title: LocalizedStringResource {
        switch self {
        case .network: "联网"
        case .networkLan: "访问局域网"
        case .storage: "保存数据"
        case .source: "提供音源"
        case .account: "登录账号"
        case .playerRead: "查看正在播放"
        case .playerControl: "控制播放"
        case .playbackModify: "决定怎么播放"
        case .lyricsModify: "修改歌词"
        case .searchModify: "调整搜索结果"
        case .listsModify: "整理歌单和首页推荐"
        case .metadataModify: "修正歌曲信息"
        case .downloads: "过问下载"
        case .libraryRead: "查看本地歌单"
        case .libraryWrite: "修改本地歌单"
        case .platformRead: "查看平台账号"
        case .platformWrite: "修改平台账号"
        case .server: "开放端口"
        case .serverLan: "让局域网访问端口"
        case .menu: "添加菜单项"
        case .toast: "显示提示"
        case .dialog: "显示弹窗"
        case .share: "复制、分享和打开网页"
        case .background: "调整动态背景"
        case .effect: "添加动效"
        case .icon: "更换图标"
        case .theme: "更换主题色"
        case .text: "替换界面文字"
        case .audioEffects: "处理声音"
        case .audioRead: "读取正在播放的声音"
        case .historyRead: "查看收听记录"
        case .downloadsRead: "查看下载的歌曲"
        case .downloadsWrite: "下载和删除歌曲"
        case .vibrate: "震动"
        case .sound: "播放提示音"
        case .volume: "调整音量"
        case .device: "了解手机状态"
        case .historyModify: "过问最近播放"
        case .gesture: "接管播放页手势"
        case .page: "添加页面"
        case .bar: "在应用里添加按钮、标签和卡片"
        case .home: "接管首页"
        }
    }

    /// [hosts] 只影响联网这一项
    func detail(hosts: [String]) -> LocalizedStringResource {
        switch self {
        case .network where hosts.isEmpty: "只能访问你在登录时亲手填写的服务器"
        case .network where hosts.contains("*"): "可以连接任何网站，但看不到你在其他平台的登录信息"
        case .network: "只能访问下面列出的网站，看不到你在其他平台的登录信息"
        case .networkLan: "可以连接家里的路由器、NAS 等设备，只在模组需要连接自建服务器时允许"
        case .storage: "保存自己的缓存和记录，读不到你的文件"
        case .source: "在探索页、媒体库和搜索里添加歌曲，并提供播放地址"
        case .account: "你在它的登录框里填写的账号和密码会交给模组"
        case .playerRead: "知道当前歌曲、播放状态和进度，也知道音质、音量、定时停止，以及声音从扬声器还是耳机出来。能联网的模组可以把这些发给它的服务器"
        case .playerControl: "播放、暂停、切歌和调整进度"
        case .playbackModify: "播放任何歌曲前都会问它。它可以换成别的音频、换音质、不让播放、决定下一首和放完以后接着放什么，或者重排整个队列"
        case .lyricsModify: "歌词显示前可以改写或补充"
        case .searchModify: "能看到你搜索的内容，可以改写关键词、过滤和重新排序结果。能联网的模组可以把这些发给它的服务器"
        case .listsModify: "打开歌单和首页时能看到里面有什么，可以隐藏、重新排序、改显示的名字。存着的歌单不会变"
        case .metadataModify: "正在播放的歌可以换上它给的歌名、歌手和封面，通知、锁屏和车机上显示的文字也可以由它决定。你自己改过的歌名和封面优先"
        case .downloads: "下载前可以拦下一首歌，可以修正写进文件里的歌名和歌手，下载完会收到通知"
        case .libraryRead: "读取你的歌单和里面的歌曲，还有收藏的歌曲、歌单、专辑和歌手"
        case .libraryWrite: "可以新建歌单、改名和排序，往歌单和收藏里添加或移出歌曲，收藏或取消收藏歌单、专辑和歌手。删除歌单每次都会先问你"
        case .platformRead: "可以看到你在网易云音乐、哔哩哔哩和 YouTube Music 账号里的歌单、收藏的专辑和歌手、每日推荐和稍后再看，并在这些平台上搜索。能联网的模组可以把这些发出去。拿不到登录凭据"
        case .platformWrite: "可以在这些账号里新建歌单、添加歌曲和点喜欢，改动会直接出现在对应的平台上。移出歌曲和取消喜欢每次都会先问你"
        case .server: "在这台设备上开放一个端口，让别的程序使用这个模组"
        case .serverLan: "同一个 Wi-Fi 里的其他设备也能访问模组开放的端口"
        case .menu: "在歌曲、歌单、专辑和歌手的菜单里添加操作"
        case .toast: "弹出带有模组名字的短提示"
        case .dialog: "在你点了它的菜单或按钮以后弹出窗口，写明模组的名字"
        case .share: "在你点了它的菜单或按钮以后，写入剪贴板、分享文字或打开网页。打开网页前会先让你看网址。你分享歌曲时，附带的文字也可以由它改写。不能读取剪贴板"
        case .background: "修改播放页动态背景的颜色、速度，或换成自己的画面"
        case .effect: "在播放页和封面上叠加画面，持续掉帧时会自动关闭"
        case .icon: "更换底部导航栏的图标，并在首页标题旁加一个小装饰"
        case .theme: "代替你选的主题色，停用模组就恢复"
        case .text: "可以改写应用里的文字，按钮的说明也可能被改。模组管理和授权页面不受影响"
        case .audioEffects: "改变音乐听起来的样子，例如低音、混响和压缩。它拿不到声音本身，播放时会多用一点电"
        case .audioRead: "知道播放中的声音每一刻的音高、响度和鼓点。得不到录音，也碰不到麦克风，但能联网的模组可以把这些发出去，据此猜出在听什么"
        case .historyRead: "可以看到你听过的每一首歌、听了多少次和多久，以及是哪一天听的。能联网的模组可以把这些发出去。只能看，不能修改或删除"
        case .downloadsRead: "可以看到你下载了哪些歌、文件多大和什么时候下载的，看不到文件在哪里。能联网的模组可以把这份名单发出去"
        case .downloadsWrite: "可以替你下载歌曲，或者删掉已经下载的文件。每次都会先列出歌曲问你"
        case .vibrate: "用点击、心跳、蓄力等触感给你反馈。一次最长 1 秒，也不能一直震个不停"
        case .sound: "响一下模组自带的短声音，最长 10 秒。手机静音时不响，也不打断正在放的歌"
        case .volume: "读取和调整手机的媒体音量。iOS 只让用户自己调音量，所以这一项在这里不起作用"
        case .device: "知道用的是 Wi-Fi 还是流量、是否在充电、应用是否开着、界面是深色还是浅色。不知道是哪个 Wi-Fi，也不知道电量"
        case .historyModify: "歌曲记进最近播放前会问它，它可以让某首歌不记下来。看不到也改不了已有的记录"
        case .gesture: "你在播放页、封面和歌词上双击、长按、滑动或拖动封面时，可以由它来处理，应用原来的操作会让给它。它只知道是哪种手势，不知道手指在哪里"
        case .page: "能有自己的页面，内容由模组决定，样子由应用来画。页面标题是模组写的，请不要在里面输入其他应用的密码"
        case .bar: "能在顶栏放按钮，在媒体库和探索页里放标签，在首页、歌单、播放页的更多面板等地方放小卡片。按钮放多了会收进菜单，不会挤走应用自己的"
        case .home: "可以把首页整个换成它自己的页面，或者调整首页各部分的先后、藏起其中几个。你随时可以换回应用自己的首页"
        }
    }

    var symbol: String {
        switch self {
        case .network: "globe"
        case .networkLan: "wifi.router"
        case .storage: "internaldrive"
        case .source: "music.note.list"
        case .account: "person.crop.circle"
        case .playerRead: "waveform"
        case .playerControl: "play.circle"
        case .playbackModify: "arrow.left.arrow.right"
        case .lyricsModify: "quote.bubble"
        case .searchModify: "text.magnifyingglass"
        case .listsModify: "arrow.up.arrow.down"
        case .metadataModify: "tag"
        case .downloads: "arrow.down.circle"
        case .libraryRead: "music.note"
        case .libraryWrite: "text.badge.plus"
        case .platformRead: "cloud"
        case .platformWrite: "icloud.and.arrow.up"
        case .server: "server.rack"
        case .serverLan: "network"
        case .menu: "ellipsis.circle"
        case .toast: "bell"
        case .dialog: "bubble.left"
        case .share: "square.and.arrow.up"
        case .background: "photo"
        case .effect: "sparkles"
        case .icon: "app.badge"
        case .theme: "paintpalette"
        case .text: "textformat"
        case .audioEffects: "slider.vertical.3"
        case .audioRead: "waveform.path.ecg"
        case .historyRead: "clock.arrow.circlepath"
        case .downloadsRead: "tray.full"
        case .downloadsWrite: "square.and.arrow.down.on.square"
        case .vibrate: "iphone.radiowaves.left.and.right"
        case .sound: "bell.badge"
        case .volume: "speaker.wave.2"
        case .device: "iphone"
        case .historyModify: "clock.badge.checkmark"
        case .gesture: "hand.tap"
        case .page: "rectangle.on.rectangle"
        case .bar: "rectangle.topthird.inset.filled"
        case .home: "house"
        }
    }

    /// 列表里用小图标说明这个模组带来了什么。联网、保存数据这类手段不算功能，不列出来
    var isCapability: Bool {
        switch self {
        case .source, .playbackModify, .lyricsModify, .searchModify, .listsModify, .metadataModify, .downloads, .libraryWrite, .platformWrite, .menu,
             .background, .effect, .icon, .theme, .text, .audioEffects, .downloadsWrite: true
        default: false
        }
    }
}

/// 模组说的平台编号换成平台的名字。一次牵涉几个平台时编号用斜杠隔开
func modPlatformName(_ ids: String) -> String {
    ids.split(separator: "/").map { id in
        switch id {
        case "netease": String(localized: Platform.netease.displayName)
        case "bilibili": String(localized: Platform.bilibili.displayName)
        case "youtube": String(localized: Platform.youtube.displayName)
        case "server": String(localized: Platform.subsonic.displayName)
        case "mod": String(localized: Platform.mod.displayName)
        default: String(id)
        }
    }
    .formatted(.list(type: .and))
}

extension ModTrouble {
    /// 应用自己知道原因的，换成用户看得懂的话；其他的为空
    var known: LocalizedStringResource? {
        switch kind {
        case .missingPermission:
            "需要「\(ModRightText(rawValue: detail).map { String(localized: $0.title) } ?? detail)」权限，可以在设置 → 模组里打开"
        case .stopped: "模组没有在运行，确认它已经打开，然后再试一次"
        case .timeout: "模组一直没有回应，请稍后再试"
        case .signedOut: "还没有登录\(modPlatformName(detail))，请先在设置里登录"
        case .renewed: "登录刚刚续好，请再试一次"
        case .expired: "登录已过期，请重新登录"
        case .missingMod: "这首歌来自模组，但模组没有安装、已停用或没有音源权限"
        case .insecureAddress: "只支持 https 开头的链接"
        case .badServer: "服务器地址不正确"
        case .noHeader: "这不是模组脚本：文件开头缺少说明信息"
        case .noName: "模组没有写名字"
        case .badId: "模组的标识不合规：\(detail)"
        case .unsupportedApi: "这个模组需要更新版本的 NeriPlayer（接口 \(detail)）"
        case .unknownPermission: "模组申请了不存在的权限：\(detail)"
        case .badHost: "联网权限里的网站写得不对：\(detail)"
        case .badSetting: "模组的设置项写得不对：\(detail)"
        case .badUpdateUrl: "模组的更新地址必须是 https：\(detail)"
        case .tooLarge: "脚本太大"
        case .badArchive: "这个 ZIP 文件损坏了，或者打不开"
        case .noEntry: "这个 ZIP 不是模组：里面没有 mod.js"
        case .badPath: "模组里有个文件用不了。\(detail)"
        case .badWords: "有个语言文件写得不对。\(detail)"
        case .packageTooLarge: "模组太大了。最多 \(Int(ModLimits.shared.FILES)) 个文件，加起来不超过 \(Int(ModLimits.shared.MEGABYTES)) MB"
        case .reason: "\(detail)"
        default: nil
        }
    }

    var text: LocalizedStringResource {
        if let known { return known }
        return kind == .unplayable ? "模组音源无法播放：\(detail)" : "没能完成：\(detail)"
    }
}

extension Error {
    var modTrouble: ModTrouble? { ((self as NSError).userInfo["KotlinException"] as? NeriException)?.trouble }
}

extension ModNotice {
    /// 提示里一定写着模组的名字，用户才知道不是应用在说
    var words: LocalizedStringResource? {
        switch kind {
        case .message, .fromSource: "\(modName)：\(text)"
        case .copied: "已复制"
        case .refusedPlay: "模组「\(modName)」跳过了《\(text)》"
        case .refusedDownload: "模组「\(modName)」没让下载《\(text)》"
        case .refusedQueue: "模组没有允许播放队列里的任何一首歌"
        case .failed: known ?? "模组「\(modName)」没能完成这个操作"
        case .notLiked: known ?? "\(modName)：没能同步到账号，这里的收藏不受影响"
        case .notSaved: known ?? "\(modName)：这里已经改好，账号里没有改成"
        case .radioEmpty: "\(modName) 暂时没有可以接着放的歌"
        case .radioDisliked: "\(modName) 给的歌都在不喜欢名单里"
        default: nil
        }
    }

    private var known: LocalizedStringResource? { trouble?.known.map { "\(modName)：\(String(localized: $0))" } }

    var symbol: String {
        switch kind {
        case .message: "puzzlepiece.extension"
        case .fromSource: "info.circle"
        case .radioEmpty: "infinity"
        case .radioDisliked: "hand.thumbsdown"
        case .copied: "doc.on.doc"
        case .refusedPlay, .refusedDownload, .refusedQueue: "hand.raised"
        case .failed, .notLiked, .notSaved: "exclamationmark.triangle"
        default: "checkmark"
        }
    }
}
