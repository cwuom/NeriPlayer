import Foundation

/// 和声音有关的全部设置
nonisolated struct SoundSettings: Codable, Equatable, Sendable {
    var effects = SoundEffects()
    /// -1 全在左，1 全在右
    var balance = 0.0
    /// 逐曲均衡音量，每首歌的响度会记住
    var levels = false
    var tuning = LevelTuning()
    var fades = FadeSettings()
    /// 不抢占其他应用的声音，两边一起响
    var mixesWithOthers = false
}

/// 音量均衡的细调，档位和安卓一样，单位都是分贝
nonisolated struct LevelTuning: Codable, Equatable, Sendable {
    /// 偏轻的歌最多拉高多少，0 是只压低不拉高
    var maxBoost = 6
    var netease = 0
    var bilibili = 0
    var youtube = 0
    /// 本地歌曲和音乐服务器
    var others = 0

    static let boosts = [0, 3, 6, 9, 12, 15]
    static let offsets = -6...6

    var offsets: [Int] { [netease, bilibili, youtube, others] }

    static func gain(_ decibels: Int) -> Float { pow(10, Float(decibels) / 20) }
}

nonisolated struct FadeSettings: Codable, Equatable, Sendable {
    /// 开始和暂停
    var onPlay = true
    var playIn = 500.0
    var playOut = 500.0
    /// 手动切歌。自动接下一首时保持无缝，不插进淡入淡出
    var onSkip = true
    var skipIn = 500.0
    var skipOut = 500.0

    /// 毫秒
    static let range = 0.0...3000.0
}

/// 下面几个结构的字段名和安卓存的 JSON 完全一致，参数解析、备份和分享码都靠它互通，不要改名
nonisolated struct SoundEffects: Codable, Equatable, Sendable {
    var version = 2
    var main = SoundProfile()
    var perOutputEnabled = false
    var outputProfiles: [String: SoundProfile] = [:]
    var userPresets: [SavedPreset] = []
    var speaker = SpeakerTuning()
    var powerMode = "balanced"
    var autoHeadroom = true
    var applyInUsbExclusive = false
    /// 变速时音调跟着变，像唱片转快转慢
    var speedPitchLinked = true
    var speedEnabled = true
    var storedSpeed: Float = 1
    var storedPitch: Float = 1
    var deviceProfiles: [String: SoundProfile] = [:]

    static let speeds: ClosedRange<Float> = 0.25...3
    static let semitones: ClosedRange<Float> = -12...12

    var speed: Float { speedEnabled ? storedSpeed : 1 }

    /// 单独升降的半音数。跟着速度走的那种由播放器自己变，这里是 0
    var semitones: Float { speedEnabled && !speedPitchLinked ? pitchOffset : 0 }

    /// 安卓存的是频率倍数，界面上用半音
    var pitchOffset: Float {
        get { (12 * log2(storedPitch) * 2).rounded() / 2 }
        set { storedPitch = pow(2, newValue / 12) }
    }

    func profile(for output: SoundOutput) -> SoundProfile {
        guard perOutputEnabled else { return main }
        return output.deviceKey.flatMap { deviceProfiles[$0] } ?? outputProfiles[output.route.rawValue] ?? main
    }

    func isBound(to output: SoundOutput) -> Bool { output.deviceKey.map { deviceProfiles[$0] != nil } ?? false }

    /// 这个输出的音效存在哪一份里，几个输出可能共用一份
    func slot(for output: SoundOutput) -> String {
        guard perOutputEnabled else { return "main" }
        return output.deviceKey.flatMap { deviceProfiles[$0] == nil ? nil : $0 } ?? output.route.rawValue
    }

    mutating func update(for output: SoundOutput, _ change: (inout SoundProfile) -> Void) {
        var profile = profile(for: output)
        change(&profile)
        if !perOutputEnabled {
            main = profile
        } else if let key = output.deviceKey, deviceProfiles[key] != nil {
            deviceProfiles[key] = profile
        } else {
            outputProfiles[output.route.rawValue] = profile
        }
    }

    mutating func bind(_ output: SoundOutput, _ isBound: Bool) {
        guard let key = output.deviceKey else { return }
        deviceProfiles[key] = isBound ? profile(for: output) : nil
    }
}

nonisolated struct SoundProfile: Codable, Equatable, Sendable {
    var enabled = false
    var presetId = SoundProfile.flat
    var sound = SoundShape()

    static let flat = "flat"
    static let custom = "custom"

    /// 自己调了哪一项
    mutating func adjust(_ shape: SoundShape) {
        guard shape != sound else { return }
        self = SoundProfile(enabled: true, presetId: shape == SoundShape() ? Self.flat : Self.custom, sound: shape)
    }

    /// 换风格时留着耳机校正
    mutating func apply(preset id: String, _ shape: SoundShape) {
        var next = shape
        next.parametricEnabled = sound.parametricEnabled
        next.parametricBands = sound.parametricBands
        self = SoundProfile(enabled: true, presetId: id, sound: next)
    }
}

nonisolated struct SavedPreset: Codable, Equatable, Identifiable, Sendable {
    var id: String
    var name: String
    var sound: SoundShape

    static let limit = 50
    static let nameLimit = 24
}

nonisolated struct SpeakerTuning: Codable, Equatable, Sendable {
    var enabled = false
    var size = "phone"
    var protectionHz: Float = 0
    var bassHarmonics: Float = 0.5
    var loudness: Float = 0.4
    var clarity: Float = 0.3
    var stereoExpand: Float = 0.3
}

nonisolated struct ToneBand: Codable, Hashable, Sendable {
    var enabled = true
    var type = Kind.peak.rawValue
    var frequencyHz: Float = 1000
    var gainDb: Float = 0
    var q: Float = 0.707

    static let limit = 10

    enum Kind: String, CaseIterable, Sendable {
        case peak, lowShelf = "low_shelf", highShelf = "high_shelf", lowPass = "low_pass", highPass = "high_pass", notch, bandPass = "band_pass"

        var usesGain: Bool { self == .peak || self == .lowShelf || self == .highShelf }
    }

    var kind: Kind {
        get { Kind(rawValue: type) ?? .peak }
        set { type = newValue.rawValue }
    }
}

nonisolated struct SoundShape: Codable, Equatable, Sendable {
    static let bands: [Float] = [31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16_000]
    static let bandLimit: Float = 12

    var preampDb: Float = 0
    var equalizerEnabled = true
    var equalizerBandsDb = [Float](repeating: 0, count: bands.count)
    var parametricEnabled = false
    var parametricBands: [ToneBand] = []
    var bassDb: Float = 0
    var bassFrequencyHz: Float = 100
    var trebleDb: Float = 0
    var trebleFrequencyHz: Float = 8000
    var virtualBass: Float = 0
    var virtualBassFrequencyHz: Float = 100
    var warmth: Float = 0
    var clarity: Float = 0
    var clarityFrequencyHz: Float = 5000
    var vocal: Float = 0
    var vocalRemoval: Float = 0
    var stereoWidth: Float = 1
    var monoBassHz: Float = 0
    var mono = false
    var swapChannels = false
    var crossfeed: Float = 0
    var surround: Float = 0
    var reverb: Float = 0
    var reverbRoom: Float = 0.5
    var reverbDamping: Float = 0.5
    var reverbPreDelayMs: Float = 10
    var compressorEnabled = false
    var compressorThresholdDb: Float = -18
    var compressorRatio: Float = 2
    var compressorAttackMs: Float = 10
    var compressorReleaseMs: Float = 150
    var compressorKneeDb: Float = 6
    var compressorMakeupDb: Float = 0
    var outputGainDb: Float = 0
    var limiterEnabled = true
    var limiterCeilingDb: Float = -1
    var limiterReleaseMs: Float = 80
    var toneEnabled = true
    var spaceEnabled = true
    var dynamicsEnabled = true

    /// 一个滑块管整个压缩器，换算和安卓一样
    var compression: Float {
        get { compressorEnabled ? min(1, max(0, (-compressorThresholdDb - 10) / 26)) : 0 }
        set {
            guard newValue > 0 else {
                compressorEnabled = false
                return
            }
            compressorEnabled = true
            compressorThresholdDb = -10 - 26 * newValue
            compressorRatio = 1.5 + 4.5 * newValue
            compressorAttackMs = 12 - 6 * newValue
            compressorReleaseMs = 180
            compressorKneeDb = 8
            compressorMakeupDb = 0.5 * -compressorThresholdDb * (1 - 1 / compressorRatio)
        }
    }
}

/// 声音正从哪里出来
nonisolated struct SoundOutput: Equatable, Sendable {
    enum Route: String, Sendable { case speaker, wired, bluetooth, usb, hdmi, other }

    var route = Route.speaker
    var name: String?

    /// 能按名字认出来的设备可以单独存一份音效
    var deviceKey: String? {
        guard let name, !name.isEmpty, [.bluetooth, .usb, .hdmi].contains(route) else { return nil }
        return "\(route.rawValue):\(name)"
    }
}
