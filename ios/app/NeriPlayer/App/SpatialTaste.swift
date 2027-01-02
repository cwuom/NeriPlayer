import Foundation

/// 每个人自己调的空间音频，默认值是盲听用的那一套。随时可以改，正在放的歌跟着变
nonisolated struct SpatialTaste: Codable, Equatable, Sendable {
    enum Way: String, Codable, CaseIterable, Identifiable, Sendable {
        /// 乐器分开摆
        case placed
        /// 按歌选
        case auto
        /// 左右原样放在前面两侧
        case plain

        var id: Self { self }

        /// 以后多了别的摆法，旧版本读到时当成默认的，不连累别的设置
        init(from decoder: any Decoder) throws { self = (try? decoder.singleValueContainer().decode(String.self)).flatMap(Self.init) ?? .placed }
    }

    /// 再大的话，认错乐器的地方就听得出来
    static let strengths: ClosedRange<Float> = -6...6
    static let depths: ClosedRange<Float> = 0...2
    /// 头最多比普通大小大或者小一成半
    static let heads: ClosedRange<Float> = 0.85...1.15

    var way = Way.placed
    /// 人声和伴奏自动平衡，低音和高音也先调匀，下面的强弱在它的基础上加减
    var calibrates = true
    /// 分贝。人声是相对伴奏的，正的多点人声，负的多点伴奏
    var voice: Float = 0
    var drums: Float = 0
    var bass: Float = 0
    var others: Float = 0
    var low: Float = 0
    var high: Float = 0
    /// 1 是全在正中，0 照原曲的左右
    var centre: Float = 1
    /// 乐器往身后放多少，1 是按歌算的
    var behind: Float = 1
    /// 鼓有几成在身后
    var drumsBehind: Float = 0
    /// 挤在中间的鼓和乐器散开多少，1 是按歌算的
    var open: Float = 1
    /// 音色补回多少
    var tone: Float = 1
    /// 右边比左边大多少分贝
    var balance: Float = 0
    /// 房间感，由应用渲染时才有
    var room: Float = 1
    /// 头是普通大小的几倍，越大两侧的声音越靠外；由应用渲染时才有
    var head: Float = 1

    /// 现在这一套和默认的不一样
    var isChanged: Bool { self != SpatialTaste() }

    /// 超出范围的由核心收回来
    var native: NeriSpatialTaste {
        let way = switch way {
        case .auto: NeriSpatialWayAuto
        case .placed: NeriSpatialWayPlaced
        case .plain: NeriSpatialWayPlain
        }
        return NeriSpatialTaste(
            way: way, calibrates: calibrates, voice: voice, drums: drums, bass: bass, others: others, low: low, high: high,
            centre: centre, behind: behind, drumsBehind: drumsBehind, open: open, tone: tone, balance: balance, room: room, head: head
        )
    }
}

extension SpatialTaste {
    /// 以后多了新的一项，以前存的里面没有，只有那一项用默认的
    nonisolated init(from decoder: any Decoder) throws {
        let saved = try decoder.container(keyedBy: CodingKeys.self)
        func read<Value: Decodable>(_ key: CodingKeys, into value: inout Value) {
            if let known = try? saved.decode(Value.self, forKey: key) { value = known }
        }
        self.init()
        read(.way, into: &way)
        read(.calibrates, into: &calibrates)
        read(.voice, into: &voice)
        read(.drums, into: &drums)
        read(.bass, into: &bass)
        read(.others, into: &others)
        read(.low, into: &low)
        read(.high, into: &high)
        read(.centre, into: &centre)
        read(.behind, into: &behind)
        read(.drumsBehind, into: &drumsBehind)
        read(.open, into: &open)
        read(.tone, into: &tone)
        read(.balance, into: &balance)
        read(.room, into: &room)
        read(.head, into: &head)
    }
}
