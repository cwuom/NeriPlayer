import AudioToolbox
import AVFoundation
import os

/// 响一下模组带来的提示音。走的是系统提示音那条路：手机静音时不响，正在放的歌不停也不变轻。
/// 一次只响一个，新的接替前面的
nonisolated enum ModChime {
    private struct Playing {
        let id: SystemSoundID
        let file: URL
    }

    private static let playing = OSAllocatedUnfairLock<Playing?>(initialState: nil)
    private static let longest = 10.0

    /// 放不了时返回原因，写给做模组的人看
    static func play(_ sound: Data, volume: Float) -> String? {
        let name = UUID().uuidString
        let folder = FileManager.default.temporaryDirectory
        let source = folder.appending(path: "\(name).\(kind(of: sound))"), file = folder.appending(path: "\(name).caf")
        defer { try? FileManager.default.removeItem(at: source) }
        do {
            try sound.write(to: source)
            guard try convert(source, to: file, volume: volume) else { return "the sound is longer than \(Int(longest)) seconds" }
        } catch {
            try? FileManager.default.removeItem(at: file)
            return "this device cannot play the sound"
        }
        var id: SystemSoundID = 0
        guard AudioServicesCreateSystemSoundID(file as CFURL, &id) == kAudioServicesNoError else {
            try? FileManager.default.removeItem(at: file)
            return "this device cannot play the sound"
        }
        let next = Playing(id: id, file: file)
        stop(playing.withLock { last in (last, last = next).0 })
        #if targetEnvironment(simulator)
        // 模拟器的声音会从开发者的电脑里放出来
        guard UserDefaults.standard.bool(forKey: "simulatorSound") else { return finish(id) }
        #endif
        AudioServicesPlaySystemSoundWithCompletion(id) { _ = finish(id) }
        return nil
    }

    @discardableResult
    private static func finish(_ id: SystemSoundID) -> String? {
        stop(playing.withLock { last in
            guard last?.id == id else { return nil }
            return (last, last = nil).0
        })
        return nil
    }

    private static func stop(_ last: Playing?) {
        guard let last else { return }
        AudioServicesDisposeSystemSoundID(last.id)
        try? FileManager.default.removeItem(at: last.file)
    }

    /// 系统提示音只认没压缩过的声音，也没有音量可调，所以先解开、调好大小
    static func convert(_ source: URL, to target: URL, volume: Float) throws -> Bool {
        let input = try AVAudioFile(forReading: source), format = input.processingFormat
        guard Double(input.length) <= longest * format.sampleRate else { return false }
        guard let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: max(1, AVAudioFrameCount(input.length))) else { throw CocoaError(.fileReadCorruptFile) }
        try input.read(into: buffer)
        if volume != 1, let channels = buffer.floatChannelData {
            for channel in 0..<Int(format.channelCount) { for frame in 0..<Int(buffer.frameLength) { channels[channel][frame] *= volume } }
        }
        let settings: [String: Any] = [
            AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: format.sampleRate, AVNumberOfChannelsKey: format.channelCount,
            AVLinearPCMBitDepthKey: 16, AVLinearPCMIsFloatKey: false, AVLinearPCMIsBigEndianKey: false
        ]
        let output = try AVAudioFile(forWriting: target, settings: settings, commonFormat: format.commonFormat, interleaved: format.isInterleaved)
        try output.write(from: buffer)
        return true
    }

    /// 系统靠后缀认格式，这里只有内容，按开头几个字节判断
    static func kind(of sound: Data) -> String {
        let head = [UInt8](sound.prefix(12))
        guard head.count == 12 else { return "wav" }
        if head.starts(with: Array("fLaC".utf8)) { return "flac" }
        if head.starts(with: Array("OggS".utf8)) { return "ogg" }
        if head.starts(with: Array("ID3".utf8)) { return "mp3" }
        if head[4...7].elementsEqual("ftyp".utf8) { return "m4a" }
        // 后面两位是 0 的是 ADTS 的 AAC，不是的是 MP3
        if head[0] == 0xFF, head[1] & 0xE0 == 0xE0 { return head[1] & 0x06 == 0 ? "aac" : "mp3" }
        return "wav"
    }
}
