import AVFoundation

/// 正在放的声音实际是什么编码、多高的采样率。从解码器读出来的，不是平台写的
nonisolated struct AudioDetails: Equatable, Sendable {
    var codec: String
    var sampleRate: Double
    /// 有损编码没有位深，为 0
    var bits: Int
    var channels: Int

    /// 例如 `FLAC · 24 bit · 48 kHz`
    var text: String {
        let rate = (sampleRate / 1000).formatted(.number.precision(.fractionLength(0...1)))
        let parts: [String?] = [codec, bits > 0 ? "\(bits) bit" : nil, sampleRate > 0 ? "\(rate) kHz" : nil]
        return parts.compactMap(\.self).joined(separator: " · ")
    }

    static func read(_ asset: AVAsset) async -> AudioDetails? {
        guard let track = try? await asset.loadTracks(withMediaType: .audio).first, let format = try? await track.load(.formatDescriptions).first,
              let layout = CMAudioFormatDescriptionGetStreamBasicDescription(format)?.pointee else { return nil }
        return AudioDetails(layout)
    }

    init(codec: String, sampleRate: Double, bits: Int, channels: Int) {
        (self.codec, self.sampleRate, self.bits, self.channels) = (codec, sampleRate, bits, channels)
    }

    init(_ layout: AudioStreamBasicDescription) {
        let isLossless = layout.mFormatID == kAudioFormatFLAC || layout.mFormatID == kAudioFormatAppleLossless
        codec = switch layout.mFormatID {
        case kAudioFormatFLAC: "FLAC"
        case kAudioFormatAppleLossless: "ALAC"
        case kAudioFormatLinearPCM: "PCM"
        case kAudioFormatMPEGLayer3: "MP3"
        case kAudioFormatMPEG4AAC: "AAC"
        case kAudioFormatMPEG4AAC_HE, kAudioFormatMPEG4AAC_HE_V2: "HE-AAC"
        case kAudioFormatOpus: "Opus"
        case kAudioFormatAC3: "Dolby Digital"
        case kAudioFormatEnhancedAC3: "Dolby Digital Plus"
        default: Self.name(layout.mFormatID)
        }
        // 无损格式把原始位深写在标记里
        bits = isLossless ? [1: 16, 2: 20, 3: 24, 4: 32][layout.mFormatFlags] ?? 0 : layout.mFormatID == kAudioFormatLinearPCM ? Int(layout.mBitsPerChannel) : 0
        sampleRate = layout.mSampleRate
        channels = Int(layout.mChannelsPerFrame)
    }

    /// 不认识的编码写出它的四字代号
    private static func name(_ id: AudioFormatID) -> String {
        let bytes = stride(from: 24, through: 0, by: -8).map { UInt8(truncatingIfNeeded: id >> $0) }
        return bytes.allSatisfy { (0x20..<0x7F).contains($0) } ? String(decoding: bytes, as: UTF8.self).trimmingCharacters(in: .whitespaces) : "?"
    }
}
