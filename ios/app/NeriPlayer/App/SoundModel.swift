import Foundation
import NeriCore
import Observation

/// 音效的编辑和生效。数值怎么变成引擎参数由核心算，和安卓是同一份代码
@Observable
final class SoundModel {
    struct Preset: Identifiable, Sendable {
        let id: String
        let category: Category
        let shape: SoundShape
    }

    enum Category: String, CaseIterable, Identifiable, Sendable {
        case style = "STYLE", tone = "TONE", scene = "SCENE", device = "DEVICE", mine = "MINE"
        var id: Self { self }
    }

    enum Status { case off, neutral, active }

    private let core: MusicCore
    private let store: AppSettings
    private let bridge: PlaybackBridge
    private(set) var output = SoundOutput()
    private(set) var status = Status.off
    /// 单声道、左右互换或消除人声正在起作用，空间音频这时铺不开
    private(set) var remixesChannels = false

    @ObservationIgnored
    private(set) lazy var presets: [Preset] = core.sound.presets.compactMap { preset in
        guard let category = Category(rawValue: preset.category), let shape = SoundShape(json: preset.sound) else { return nil }
        return Preset(id: preset.id, category: category, shape: shape)
    }

    init(core: MusicCore, settings: AppSettings, bridge: PlaybackBridge) {
        self.core = core
        store = settings
        self.bridge = bridge
        output = bridge.output
        bridge.onOutputChanged = { [weak self] output in
            self?.output = output
            self?.apply()
        }
        apply()
    }

    /// 设置从别处改了，重新算一遍
    func reload() { apply() }

    var settings: SoundSettings {
        get { store.sound }
        set {
            guard newValue != store.sound else { return }
            store.sound = newValue
            apply()
        }
    }

    var profile: SoundProfile {
        get { settings.effects.profile(for: output) }
        set { settings.effects.update(for: output) { $0 = newValue } }
    }

    /// 动了任何一个滑块就算“自己调”，顺带把总开关打开，不然听不到变化
    var shape: SoundShape {
        get { profile.sound }
        set { settings.effects.update(for: output) { $0.adjust(newValue) } }
    }

    /// 撤销时用。提示还在的那几秒里可能已经换了耳机，要改回的是当时那一台的
    func change(for output: SoundOutput, _ edit: (inout SoundShape) -> Void) {
        var shape = settings.effects.profile(for: output).sound
        edit(&shape)
        settings.effects.update(for: output) { $0.adjust(shape) }
    }

    func choose(_ id: String, _ shape: SoundShape) { profile.apply(preset: id, shape) }

    /// 自己存的连同耳机校正一起存着，要原样拿回来
    func choose(_ preset: SavedPreset) { profile = SoundProfile(enabled: true, presetId: preset.id, sound: preset.sound) }

    /// 每个频率点放大多少分贝，画曲线用
    func curve(_ shape: SoundShape, points: Int = 96) -> [Double] {
        let values = core.sound.curve(sound: shape.json, points: Int32(points))
        return (0..<values.size).map { Double(values.get(index: $0)) }
    }

    /// 限幅器刚刚压低了多少、处理占了多少时间
    var meter: NeriSoundMeter { bridge.meter }

    /// 有模组的画面跟着音乐动，背景没开“跟着音乐起伏”时也要听
    var modsListen = false { didSet { if modsListen != oldValue { apply() } } }

    /// 正听到的这一刻有多响、有没有鼓点
    func pulse() -> SoundPulse.Moment { bridge.pulse() }

    private func apply() {
        let sound = store.sound, effects = sound.effects
        let plan = core.sound.plan(settings: effects.json, route: output.route.rawValue, device: output.name, besideSpatialAudio: false)
        let spread = core.sound.plan(settings: effects.json, route: output.route.rawValue, device: output.name, besideSpatialAudio: true)
        var values = SoundTarget.Values()
        for index in 0..<min(values.params.count, Int(plan.params.size)) {
            values.params[index] = plan.params.get(index: Int32(index))
            values.spreadParams[index] = spread.params.get(index: Int32(index))
        }
        (values.usesEffects, values.usesEffectsWhenSpread) = (plan.isActive, spread.isActive)
        values.remixesChannels = plan.remixesChannels
        remixesChannels = plan.remixesChannels
        values.levels = sound.levels
        values.maxGain = LevelTuning.gain(sound.tuning.maxBoost)
        values.sourceGains = sound.tuning.offsets.map(LevelTuning.gain)
        values.balance = Float(sound.balance)
        values.semitones = effects.semitones
        bridge.apply(values, sound)
        bridge.follow(music: modsListen || store.look.followsMusic && store.look.playerBackground == .flowing)
        if core.player.current.rate != effects.speed { core.player.changeRate(rate: effects.speed) }
        let enabled = effects.profile(for: output).enabled
        status = plan.isActive ? .active : enabled ? .neutral : .off
    }

    // MARK: 我的音效

    @discardableResult
    func save(name: String, _ shape: SoundShape) -> Bool {
        let title = String(name.trimmed.prefix(SavedPreset.nameLimit))
        guard !title.isEmpty, settings.effects.userPresets.count < SavedPreset.limit else { return false }
        let preset = SavedPreset(id: "user_\(UUID().uuidString.lowercased())", name: title, sound: shape)
        settings.effects.userPresets.append(preset)
        var next = profile
        next.enabled = true
        next.presetId = preset.id
        next.sound = shape
        profile = next
        return true
    }

    func delete(_ preset: SavedPreset) {
        settings.effects.userPresets.removeAll { $0.id == preset.id }
        if profile.presetId == preset.id { profile.presetId = SoundProfile.custom }
    }

    func shareCode(_ preset: SavedPreset) -> String { core.sound.shareCode(name: preset.name, sound: preset.sound.json) }

    /// 认不出来返回空
    func importShared(_ code: String) -> String? {
        guard let preset = core.sound.sharedPreset(code: code), let shape = SoundShape(json: preset.sound), save(name: preset.id, shape) else { return nil }
        return preset.id
    }

    // MARK: 耳机校正

    /// 去网上取校正参数要一会儿，记下是给哪个输出取的、那时校正是什么样
    struct CorrectionRequest {
        let output: SoundOutput
        fileprivate let slots: Set<String>
        fileprivate let turn: Int
        fileprivate let earlier: SoundShape
    }

    /// 每一份音效、每个输出最近一次取或者导入校正是第几次，一起数，分得出先后
    @ObservationIgnored private var correctionTurns: [String: Int] = [:]
    @ObservationIgnored private var corrections = 0

    func requestCorrection() -> CorrectionRequest {
        CorrectionRequest(output: output, slots: correctionSlots(output), turn: countCorrection(output), earlier: settings.effects.profile(for: output).sound)
    }

    /// 取的这会儿又取了别的型号、导入了别的参数，或者自己改过校正，晚到的就不能盖上去
    func isWanted(_ request: CorrectionRequest) -> Bool {
        let shape = settings.effects.profile(for: request.output).sound, earlier = request.earlier
        // 中途打开“按设备分别保存”后要写进另一份，那一份后来选过型号的也不能盖
        let latest = request.slots.union(correctionSlots(request.output)).compactMap { correctionTurns[$0] }.max()
        return latest == request.turn && shape.parametricBands == earlier.parametricBands
            && shape.parametricEnabled == earlier.parametricEnabled && shape.preampDb == earlier.preampDb
    }

    /// 除了存进哪一份，还要记是哪个输出：开关来回切时存的地方会变，同一个输出后选的还是后选的
    private func correctionSlots(_ output: SoundOutput) -> Set<String> {
        [settings.effects.slot(for: output), "output:" + (output.deviceKey ?? output.route.rawValue)]
    }

    private func countCorrection(_ output: SoundOutput) -> Int {
        corrections += 1
        for slot in correctionSlots(output) { correctionTurns[slot] = corrections }
        return corrections
    }

    /// 返回导入了几个频段、跳过几个；没有能用的内容返回空
    func importCorrection(_ text: String, for wanted: SoundOutput? = nil) -> (bands: Int, skipped: Int)? {
        let output = wanted ?? output, shape = settings.effects.profile(for: output).sound
        guard let result = core.sound.correction(text: text, sound: shape.json), let next = SoundShape(json: result.sound) else { return nil }
        _ = countCorrection(output)
        settings.effects.update(for: output) { $0.adjust(next) }
        return (Int(result.bands), Int(result.skipped))
    }

    // MARK: 按设备保存

    /// 第一次打开时用现在的声音当起点，不会一开就变回原声
    var savesPerOutput: Bool {
        get { settings.effects.perOutputEnabled }
        set {
            let current = profile
            settings.effects.perOutputEnabled = newValue
            if newValue, settings.effects.outputProfiles[output.route.rawValue] == nil { profile = current }
        }
    }
}

private extension Encodable {
    var json: String { (try? JSONEncoder().encode(self)).map { String(decoding: $0, as: UTF8.self) } ?? "{}" }
}

private extension SoundShape {
    init?(json: String) {
        guard let shape = try? JSONDecoder().decode(SoundShape.self, from: Data(json.utf8)) else { return nil }
        self = shape
    }
}
