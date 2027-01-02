import Foundation
import NeriCore
import Testing
@testable import NeriPlayer

struct SoundTests {
    private static let studio: SoundStudio = {
        // 名字固定，下次跑先清掉上次的
        let folder = URL.temporaryDirectory.appending(path: "test-sound", directoryHint: .isDirectory)
        try? FileManager.default.removeItem(at: folder)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return MusicCore(
            config: CoreConfig(
                databasePath: folder.appending(path: "library.db").path, documentsPath: folder.path, downloadsPath: folder.path,
                syncPath: folder.path, syncCachePath: folder.path, deviceName: "test", mods: .app(support: folder)
            ),
            vault: KeychainVault()
        ).sound
    }()

    /// 放一段正弦波进去，看稳定之后放大了多少分贝
    private func measure(_ values: SoundTarget.Values, frequency: Double, level: Double = 0.1, channel: Int = 0, seconds: Double = 0.6, prior: NeriLoudness = .init()) -> Double {
        let sampleRate = 48_000.0
        let target = SoundTarget()
        target.set(values)
        let processor = SoundProcessor(target: target, origin: .other, shiftsPitch: values.semitones != 0)
        processor.prepare(sampleRate: sampleRate, maxFrames: 1024, prior: prior)
        let frames = Int(sampleRate * seconds)
        var left = (0..<frames).map { Float(level * sin(2 * .pi * frequency * Double($0) / sampleRate)) }
        var right = left
        left.withUnsafeMutableBufferPointer { l in
            right.withUnsafeMutableBufferPointer { r in
                for start in stride(from: 0, to: frames, by: 1024) {
                    let pointers = [l.baseAddress! + start, r.baseAddress! + start]
                    pointers.withUnsafeBufferPointer { processor.process(channels: $0.baseAddress!, count: 2, stride: 1, frames: min(1024, frames - start)) }
                }
            }
        }
        let tail = (channel == 0 ? left : right).suffix(frames / 2)
        let rms = (tail.reduce(0) { $0 + Double($1) * Double($1) } / Double(tail.count)).squareRoot()
        return 20 * log10(max(1e-9, rms) / (level / 2.0.squareRoot()))
    }

    static func values(_ shape: SoundShape, enabled: Bool = true) throws -> SoundTarget.Values {
        var effects = SoundEffects()
        effects.main = SoundProfile(enabled: enabled, presetId: SoundProfile.custom, sound: shape)
        let json = String(decoding: try JSONEncoder().encode(effects), as: UTF8.self)
        let plan = studio.plan(settings: json, route: "speaker", device: nil, besideSpatialAudio: false)
        let spread = studio.plan(settings: json, route: "speaker", device: nil, besideSpatialAudio: true)
        var values = SoundTarget.Values()
        #expect(Int(plan.params.size) == values.params.count)
        for index in values.params.indices {
            values.params[index] = plan.params.get(index: Int32(index))
            values.spreadParams[index] = spread.params.get(index: Int32(index))
        }
        (values.usesEffects, values.usesEffectsWhenSpread, values.remixesChannels) = (plan.isActive, spread.isActive, plan.remixesChannels)
        return values
    }

    @Test func untouchedSoundIsLeftAlone() throws {
        #expect(try Self.values(SoundShape()).isNeutral, "开着音效但什么都没调，不该接进处理")
        var shape = SoundShape()
        shape.bassDb = 6
        #expect(try Self.values(shape, enabled: false).isNeutral, "调过但没打开开关，不能影响声音")
        #expect(try !Self.values(shape).isNeutral)
    }

    @Test func bassIsLeftToSpatialAudio() throws {
        var shape = SoundShape()
        (shape.bassDb, shape.virtualBass) = (6, 0.4)
        let bassOnly = try Self.values(shape)
        #expect(bassOnly.usesEffects)
        #expect(!bassOnly.usesEffectsWhenSpread, "只调了低音的歌，铺开时不该再过一遍音效")
        shape.trebleDb = 3
        #expect(try Self.values(shape).usesEffectsWhenSpread, "高音照常")
    }

    @Test func androidPresetsAllLoad() throws {
        let presets = Self.studio.presets
        #expect(presets.count == 29)
        for preset in presets {
            let shape = try JSONDecoder().decode(SoundShape.self, from: Data(preset.sound.utf8))
            #expect(shape.equalizerBandsDb.count == SoundShape.bands.count)
        }
    }

    @Test func measuredGainFollowsTheDrawnCurve() throws {
        var shape = SoundShape()
        shape.equalizerBandsDb = [6, 4, 0, -3, -6, -4, 0, 3, 5, 2]
        // 关掉限幅，量到的就是均衡器本身
        shape.limiterEnabled = false
        let curve = Self.studio.curve(sound: String(decoding: try JSONEncoder().encode(shape), as: UTF8.self), points: 97)
        let target = try Self.values(shape)
        // 自动余量会把整条线一起压低，比较形状就行
        let offsets = [16, 32, 48, 64, 80].map { index -> Double in
            let frequency = 20 * pow(1000, Double(index) / 96)
            return measure(target, frequency: frequency) - Double(curve.get(index: Int32(index)))
        }
        let spread = offsets.max()! - offsets.min()!
        #expect(spread < 0.6, "\(offsets)")
    }

    @Test func balanceQuietsOneSideOnly() {
        var target = SoundTarget.Values()
        target.balance = -1
        #expect(abs(measure(target, frequency: 1000)) < 0.1)
        #expect(measure(target, frequency: 1000, channel: 1) < -60)
    }

    @Test func levellingBringsQuietAndLoudCloser() {
        var target = SoundTarget.Values()
        target.levels = true
        let quiet = measure(target, frequency: 440, level: 0.05, seconds: 8)
        let loud = measure(target, frequency: 440, level: 0.9, seconds: 8)
        #expect(quiet > 3 && loud < -6, "小声的 \(quiet) dB，大声的 \(loud) dB")
    }

    @Test func boostLimitAndSourceOffsetsApply() {
        var target = SoundTarget.Values()
        target.levels = true
        // 音源补偿从第一下就起作用，但不会超过最大提升
        target.sourceGains = [1, 1, 1, LevelTuning.gain(4)]
        #expect(abs(measure(target, frequency: 440, level: 0.0015, seconds: 1) - 4) < 0.2)
        target.maxGain = LevelTuning.gain(3)
        #expect(abs(measure(target, frequency: 440, level: 0.0015, seconds: 1) - 3) < 0.2)
        // 只压低时，轻的歌原样放
        target.sourceGains = [1, 1, 1, 1]
        target.maxGain = LevelTuning.gain(0)
        #expect(abs(measure(target, frequency: 440, level: 0.05, seconds: 4)) < 0.1)
    }

    @Test func pitchShiftKeepsTheLevel() {
        var target = SoundTarget.Values()
        target.semitones = 4
        #expect(abs(measure(target, frequency: 440, seconds: 2)) < 1.5)
    }

    @Test func oldAndPartialSettingsKeepTheirValues() {
        let saved = Data(#"{"effects":{"main":{"enabled":true,"sound":{"bassDb":5}}},"balance":0.4}"#.utf8)
        let settings = SettingsCoder.decode(saved, fallback: SoundSettings())
        #expect(settings.balance == 0.4)
        #expect(settings.effects.main.enabled && settings.effects.main.sound.bassDb == 5)
        #expect(settings.effects.main.sound.trebleFrequencyHz == 8000 && settings.fades.playIn == 500)
    }

    @Test func eachOutputKeepsItsOwnSound() {
        var effects = SoundEffects()
        let buds = SoundOutput(route: .bluetooth, name: "Buds"), speaker = SoundOutput()
        effects.perOutputEnabled = true
        effects.update(for: speaker) { $0.presetId = "rock" }
        effects.update(for: SoundOutput(route: .bluetooth, name: "Other")) { $0.presetId = "jazz" }
        effects.bind(buds, true)
        effects.update(for: buds) { $0.presetId = "pop" }
        #expect(effects.profile(for: speaker).presetId == "rock")
        #expect(effects.profile(for: buds).presetId == "pop")
        #expect(effects.profile(for: SoundOutput(route: .bluetooth, name: "Third")).presetId == "jazz")
        effects.bind(buds, false)
        #expect(effects.profile(for: buds).presetId == "jazz")
    }

    @Test func styleKeepsTheHeadphoneCorrection() {
        var profile = SoundProfile()
        profile.sound.parametricEnabled = true
        profile.sound.parametricBands = [ToneBand(gainDb: 3)]
        var rock = SoundShape()
        rock.bassDb = 4
        profile.apply(preset: "rock", rock)
        #expect(profile.enabled && profile.sound.bassDb == 4 && profile.sound.parametricBands.count == 1)
    }

    /// 下载耳机校正时换了输出，结果还是记在点的时候那一个上
    @Test func aLateCorrectionGoesToTheOutputItWasMadeFor() {
        var effects = SoundEffects(), shape = SoundShape()
        effects.perOutputEnabled = true
        shape.parametricBands = [ToneBand(gainDb: -2)]
        effects.update(for: SoundOutput(route: .wired)) { $0.adjust(shape) }
        #expect(effects.profile(for: SoundOutput(route: .wired)).sound == shape && effects.profile(for: SoundOutput(route: .wired)).presetId == SoundProfile.custom)
        #expect(effects.profile(for: SoundOutput()) == SoundProfile())
        // 没有变化就不算动过
        var untouched = SoundProfile(enabled: false, presetId: "rock", sound: shape)
        untouched.adjust(shape)
        #expect(!untouched.enabled && untouched.presetId == "rock")
    }

    @Test func loudnessNeedsEnoughListening() {
        let scratch = Scratch()
        let folder = scratch.folder
        let memory = LoudnessMemory(directory: folder)
        memory.record("a", NeriLoudness(rms: 0.1, peak: 0.5, seconds: 10))
        #expect(memory["a"].seconds == 0, "只听了十秒不算")
        memory.record("a", NeriLoudness(rms: 0.1, peak: 0.5, seconds: 100))
        memory.record("a", NeriLoudness(rms: 0.3, peak: 0.6, seconds: 30))
        #expect(memory["a"].rms == 0.1, "短的结果不能盖掉长的")
    }

    /// 倍速菜单里总有现在用的这一种，常用的不会出现两次
    @Test func theSpeedInUseIsAlwaysInTheMenu() {
        #expect(PlaybackSpeed.choices(with: 1) == PlaybackSpeed.usual)
        #expect(PlaybackSpeed.choices(with: 1.35) == [0.5, 0.75, 0.9, 1, 1.1, 1.25, 1.35, 1.5, 2])
        #expect(PlaybackSpeed.choices(with: 1.2501).count == PlaybackSpeed.usual.count)
        #expect(PlaybackSpeed.choices(with: 3).last == 3)
    }
}
