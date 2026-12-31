import Foundation
import NeriCore

/// 播放相关的偏好，整份存成一个 JSON
struct PlaybackSettings: Codable, Equatable {
    /// 三个平台的音质名，存 [AudioQuality.name]
    struct Quality: Codable, Equatable {
        var netease = "LOSSLESS"
        var bilibili = "LOSSLESS"
        var youtube = "LOSSLESS"

        subscript(platform: Platform) -> AudioQuality {
            get {
                switch platform {
                case .bilibili: .named(bilibili)
                case .youtube: .named(youtube)
                default: .named(netease)
                }
            }
            set {
                switch platform {
                case .bilibili: bilibili = newValue.name
                case .youtube: youtube = newValue.name
                default: netease = newValue.name
                }
            }
        }

        static let cellular = Quality(netease: "HIGH", bilibili: "HIGH", youtube: "HIGH")
    }

    var wifi = Quality()
    var cellular = Quality.cellular

    /// 重新打开后接着上次的位置放、保持上次的循环和随机
    var keepsPosition = true
    var keepsMode = true
    var resumesLongItems = true
    var skipsSegments = false
    /// 私人漫游和普通队列也按「不喜欢」名单跳过
    var skipsDisliked = true
    var findsLocalSource = false
    var findsBiliSource = false

    var reportsNetease = false
    var reportsBilibili = false
    var reportsServers = false

    /// 定时器上次选的分钟数，和到点后要不要放完当前这首
    var sleepMinutes = 30
    var sleepFinishesSong = false
    /// 播放页底栏放哪些、谁在前面。空的表示默认，以后调整默认值时会跟着变
    var toolbar: [String] = []
    /// 用户把选播放设备的按钮拖离了中间
    var freesOutput = false

    /// `savesData` 时快放完才准备下一首
    func options(onCellular: Bool, savesData: Bool = false) -> PlaybackOptions {
        let quality = onCellular ? cellular : wifi
        return PlaybackOptions(
            netease: quality[.netease], bilibili: quality[.bilibili], youtube: quality[.youtube],
            keepsPosition: keepsPosition, keepsMode: keepsMode, resumesLongItems: resumesLongItems, skipsSegments: skipsSegments, skipsDisliked: skipsDisliked,
            findsLocalSource: findsLocalSource, findsBiliSource: findsBiliSource,
            reportsNetease: reportsNetease, reportsBilibili: reportsBilibili, reportsServers: reportsServers, preparesLate: savesData
        )
    }

    /// 播放页底栏现在的按钮。选播放设备的那个一直在正中间，除非用户亲手把它拖走
    private(set) var shownTools: [PlayerTool] {
        get {
            let chosen = toolbar.compactMap(PlayerTool.init)
            let tools = chosen.isEmpty ? PlayerTool.standard : chosen
            return freesOutput ? tools : PlayerTool.centered(tools)
        }
        set { toolbar = newValue == PlayerTool.standard ? [] : newValue.map(\.rawValue) }
    }

    mutating func addTool(_ tool: PlayerTool) {
        if tool == .output { freesOutput = false }
        shownTools += [tool]
    }

    mutating func removeTool(_ tool: PlayerTool) { shownTools = shownTools.filter { $0 != tool } }

    mutating func moveTools(from source: IndexSet, to destination: Int) {
        var next = shownTools
        let movesOutput = source.contains { next[$0] == .output }
        next.move(fromOffsets: source, toOffset: destination)
        if movesOutput { freesOutput = !PlayerTool.isCentered(next) }
        shownTools = next
    }

    mutating func resetTools() { (toolbar, freesOutput) = ([], false) }
}

extension AudioQuality {
    static func named(_ name: String) -> AudioQuality { companion.fromName(name: name) }
}
