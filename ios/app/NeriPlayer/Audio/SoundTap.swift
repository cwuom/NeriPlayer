import AVFoundation
import MediaToolbox
import os

/// 界面和音频线程共用的目标值。音频线程只尝试加锁，拿不到就沿用旧值，绝不等待
nonisolated final class SoundTarget: @unchecked Sendable {
    struct Values {
        var params = [Float](repeating: 0, count: Int(NeriSoundParamCount))
        var usesEffects = false
        var levels = false
        var balance: Float = 0
        var semitones: Float = 0
        /// 音量均衡最多放大几倍，和四种音源各自的补偿，下标见 [SoundOrigin]
        var maxGain: Float = 1.9952623
        var sourceGains: [Float] = [1, 1, 1, 1]

        /// 什么都没改时完全不插手音频，省电也不损音质
        var isNeutral: Bool { !usesEffects && !levels && balance == 0 && semitones == 0 }
    }

    private struct State {
        var values = Values()
        var version = 1
        var meter = NeriSoundMeter()
    }

    /// 模组的效果链
    let chains = ChainRoom()
    private let state = OSAllocatedUnfairLock(uncheckedState: State())

    func set(_ values: Values) {
        state.withLockUnchecked { state in
            state.values = values
            state.version += 1
        }
    }

    /// 有新值就写进 `params` 和 `controls`，返回新的版本号
    func read(after seen: Int, origin: SoundOrigin, params: UnsafeMutablePointer<Float>, controls: inout NeriSoundControls) -> Int {
        state.withLockIfAvailableUnchecked { state in
            guard state.version != seen else { return seen }
            for index in 0..<Int(NeriSoundParamCount) { params[index] = state.values.params[index] }
            controls.usesEffects = state.values.usesEffects
            controls.levels = state.values.levels
            controls.balance = state.values.balance
            controls.semitones = state.values.semitones
            controls.maxGain = state.values.maxGain
            controls.sourceGain = state.values.sourceGains[origin.rawValue]
            return state.version
        } ?? seen
    }

    func report(_ meter: NeriSoundMeter) { state.withLockIfAvailableUnchecked { $0.meter = meter } }

    var meter: NeriSoundMeter { state.withLockUnchecked { $0.meter } }
}

/// 声音实际来自哪里。自动换源以后按换到的那边算
nonisolated enum SoundOrigin: Int, Sendable { case netease, bilibili, youtube, other }

/// 一首歌的声音处理。全部内存在准备阶段分好，处理时不分配、不等锁
nonisolated final class SoundProcessor {
    private let target: SoundTarget
    private let origin: SoundOrigin
    private let sound: OpaquePointer
    private let params: UnsafeMutablePointer<Float>
    private var controls: NeriSoundControls
    private var version = 0
    private var framesPerReport = 48_000
    private var framesSinceReport = 0

    init(target: SoundTarget, origin: SoundOrigin = .other, shiftsPitch: Bool, spreads: Bool = false) {
        self.target = target
        self.origin = origin
        sound = neri_sound_create(shiftsPitch, spreads)
        params = .allocate(capacity: Int(NeriSoundParamCount))
        params.initialize(repeating: 0, count: Int(NeriSoundParamCount))
        controls = NeriSoundControls(params: params, usesEffects: false, levels: false, balance: 0, semitones: 0, maxGain: 1.9952623, sourceGain: 1)
    }

    deinit {
        target.chains.leave(neri_sound_chain(sound))
        neri_sound_destroy(sound)
        params.deallocate()
    }

    func prepare(sampleRate: Double, maxFrames: Int, prior: NeriLoudness) {
        neri_sound_prepare(sound, sampleRate, Int32(maxFrames), prior)
        framesPerReport = Int(sampleRate)
        // 新歌从目标值直接开始，不用再渐变一遍
        version = target.read(after: 0, origin: origin, params: params, controls: &controls)
        neri_sound_update(sound, controls, true)
        target.chains.join(neri_sound_chain(sound), sampleRate: sampleRate)
    }

    func reset() { neri_sound_reset(sound) }

    /// `channels` 里每个指针是一个声道，`stride` 是同一声道相邻两个采样的间隔。有 `stage` 时把前两个铺成六个，`frame` 是歌里的第几帧
    func process(channels: UnsafePointer<UnsafeMutablePointer<Float>>, count: Int, stride: Int, frames: Int, spreading stage: SpatialStage? = nil, at frame: Int64 = 0) {
        let latest = target.read(after: version, origin: origin, params: params, controls: &controls)
        if latest != version {
            version = latest
            neri_sound_update(sound, controls, false)
        }
        if let stage {
            stage.play(in: sound, channels: channels, stride: stride, frames: frames, at: frame)
        } else {
            neri_sound_process(sound, channels, Int32(count), Int32(stride), Int32(frames))
        }
        framesSinceReport += frames
        if framesSinceReport >= framesPerReport {
            framesSinceReport = 0
            target.report(neri_sound_take_meter(sound))
        }
    }

    var loudness: NeriLoudness { neri_sound_loudness(sound) }
}

/// 把 SoundProcessor 接到 AVPlayerItem 上。开了音效、分离人声、空间音频、播放页背景要跟着音乐动，或者有模组要处理、要听声音的时候才装
nonisolated enum SoundTap {
    /// 每个条目要有自己的滤波状态，所以每次都新建。`onFinish` 在这首歌用完时给出量到的响度，不一定在主线程。
    /// 有 `stage` 时声音以六个声道离开，要给出这首歌的采样率
    static func makeMix(
        for track: AVAssetTrack, target: SoundTarget, origin: SoundOrigin, vocals: VocalFeed, pulse: SoundPulse, ear: SoundEar, shiftsPitch: Bool,
        prior: NeriLoudness, stage: (SpatialStage, rate: Int)? = nil, onFinish: @escaping @Sendable (NeriLoudness) -> Void
    ) -> AVAudioMix? {
        let processor = SoundProcessor(target: target, origin: origin, shiftsPitch: shiftsPitch, spreads: stage != nil)
        let context = Context(processor: processor, vocals: vocals, pulse: pulse, ear: ear, stage: stage?.0, prior: prior, onFinish: onFinish)
        var callbacks = MTAudioProcessingTapCallbacks(
            version: kMTAudioProcessingTapCallbacksVersion_0,
            clientInfo: Unmanaged.passRetained(context).toOpaque(),
            init: { _, info, storage in storage.pointee = info },
            finalize: { tap in Unmanaged<Context>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).release() },
            prepare: { tap, frames, format in SoundTap.context(tap).prepare(format.pointee, maxFrames: frames) },
            unprepare: { tap in SoundTap.context(tap).finish() },
            process: { tap, frames, _, buffers, framesOut, flagsOut in
                var time = CMTimeRange.invalid
                guard MTAudioProcessingTapGetSourceAudio(tap, frames, buffers, flagsOut, &time, framesOut) == noErr else {
                    framesOut.pointee = 0
                    return
                }
                let context = SoundTap.context(tap)
                if flagsOut.pointee & kMTAudioProcessingTapFlag_StartOfStream != 0 { context.restart() }
                context.process(buffers, frames: framesOut.pointee, time: time)
            }
        )
        var tap: MTAudioProcessingTap?
        // 放在变速之前：拿到的是原曲的采样和准确的位置，人声才对得上
        let status = if let stage, #available(iOS 27, *), let format = surround(rate: stage.rate) {
            MTAudioProcessingTapCreateWithPreferredFormat(kCFAllocatorDefault, &callbacks, kMTAudioProcessingTapCreationFlag_PreEffects, format, &tap)
        } else {
            MTAudioProcessingTapCreate(kCFAllocatorDefault, &callbacks, kMTAudioProcessingTapCreationFlag_PreEffects, &tap)
        }
        guard status == noErr, let tap else {
            // 没建成时系统不会调用 finalize，自己释放
            Unmanaged.passUnretained(context).release()
            return nil
        }
        let parameters = AVMutableAudioMixInputParameters(track: track)
        parameters.audioTapProcessor = tap
        let mix = AVMutableAudioMix()
        mix.inputParameters = [parameters]
        return mix
    }

    /// 左前、右前、中置、低音、左环绕、右环绕。原来的双声道会放在前两个，其余是静音
    private static func surround(rate: Int) -> CMAudioFormatDescription? {
        AVAudioChannelLayout(layoutTag: kAudioChannelLayoutTag_MPEG_5_1_A)
            .map { AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: Double(rate), interleaved: false, channelLayout: $0).formatDescription }
    }

    private static func context(_ tap: MTAudioProcessingTap) -> Context {
        Unmanaged<Context>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).takeUnretainedValue()
    }

    private final class Context {
        private let processor: SoundProcessor
        private let vocals: VocalFeed
        private let pulse: SoundPulse
        private let ear: SoundEar
        private let stage: SpatialStage?
        private let prior: NeriLoudness
        private let onFinish: @Sendable (NeriLoudness) -> Void
        private let pointers = UnsafeMutablePointer<UnsafeMutablePointer<Float>>.allocate(capacity: 8)
        private var isFloat = false
        private var isInterleaved = false
        private var hasStarted = false

        init(
            processor: SoundProcessor, vocals: VocalFeed, pulse: SoundPulse, ear: SoundEar, stage: SpatialStage?, prior: NeriLoudness,
            onFinish: @escaping @Sendable (NeriLoudness) -> Void
        ) {
            self.processor = processor
            self.vocals = vocals
            self.pulse = pulse
            self.ear = ear
            self.stage = stage
            self.prior = prior
            self.onFinish = onFinish
        }

        deinit { pointers.deallocate() }

        func prepare(_ format: AudioStreamBasicDescription, maxFrames: CMItemCount) {
            isFloat = format.mFormatID == kAudioFormatLinearPCM && format.mFormatFlags & kAudioFormatFlagIsFloat != 0 && format.mBitsPerChannel == 32
            isInterleaved = format.mFormatFlags & kAudioFormatFlagIsNonInterleaved == 0
            hasStarted = false
            let rate = format.mSampleRate > 0 ? format.mSampleRate : 48_000
            processor.prepare(sampleRate: rate, maxFrames: maxFrames, prior: prior)
            vocals.prepare(sampleRate: rate, maxFrames: maxFrames)
            pulse.prepare(sampleRate: rate)
            ear.prepare(sampleRate: rate)
        }

        func finish() { onFinish(processor.loudness) }

        /// 开头那一次刚准备好，不用再清；之后每次拖动进度都会走到这里
        func restart() {
            if hasStarted { processor.reset() }
            hasStarted = true
        }

        func process(_ list: UnsafeMutablePointer<AudioBufferList>, frames: CMItemCount, time: CMTimeRange) {
            guard isFloat, frames > 0 else { return }
            let buffers = UnsafeMutableAudioBufferListPointer(list)
            if isInterleaved {
                guard let first = buffers.first, let data = first.mData else { return }
                let channels = min(8, Int(first.mNumberChannels))
                let samples = data.assumingMemoryBound(to: Float.self)
                for channel in 0..<channels { pointers[channel] = samples + channel }
                process(count: channels, stride: channels, frames: frames, time: time)
            } else {
                var count = 0
                for buffer in buffers where count < 8 {
                    guard let data = buffer.mData else { continue }
                    pointers[count] = data.assumingMemoryBound(to: Float.self)
                    count += 1
                }
                process(count: count, stride: 1, frames: frames, time: time)
            }
        }

        private func process(count: Int, stride: Int, frames: Int, time: CMTimeRange) {
            guard count > 0 else { return }
            guard let stage, count == Int(NeriSpatialChannels) else {
                _ = vocals.process(channels: pointers, count: count, stride: stride, frames: frames, time: time)
                processor.process(channels: pointers, count: count, stride: stride, frames: frames)
                return listen(count: count, stride: stride, frames: frames, time: time)
            }
            // 铺开以后中间的声音不在前两个声道里，背景和模组要在那以前听
            let frame = vocals.process(channels: pointers, count: 2, stride: stride, frames: frames, time: time)
            listen(count: 2, stride: stride, frames: frames, time: time)
            if let frame { processor.process(channels: pointers, count: 2, stride: stride, frames: frames, spreading: stage, at: frame) }
        }

        private func listen(count: Int, stride: Int, frames: Int, time: CMTimeRange) {
            pulse.process(channels: pointers, count: count, stride: stride, frames: frames, at: time.start.seconds)
            ear.process(channels: pointers, count: count, stride: stride, frames: frames, at: time.start.seconds)
        }
    }
}
