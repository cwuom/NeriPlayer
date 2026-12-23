import Foundation

/// 从文件开头认出是哪种音频。平台报的类型常是“二进制文件”，靠它播放器和别的手机都没法放
nonisolated enum AudioContainer: String {
    case mp3 = "audio/mpeg", mp4 = "audio/mp4", flac = "audio/flac", wave = "audio/wav", aac = "audio/aac", ogg = "audio/ogg", webm = "audio/webm"

    init?(head: Data) {
        let bytes = [UInt8](head.prefix(12))
        func has(_ text: String, at offset: Int = 0) -> Bool { bytes.dropFirst(offset).starts(with: Array(text.utf8)) }
        if has("ID3") { self = .mp3 }
        else if has("fLaC") { self = .flac }
        else if has("OggS") { self = .ogg }
        else if has("RIFF"), has("WAVE", at: 8) { self = .wave }
        else if has("ftyp", at: 4) { self = .mp4 }
        else if bytes.starts(with: [0x1A, 0x45, 0xDF, 0xA3]) { self = .webm }
        else if bytes.count > 1, bytes[0] == 0xFF, bytes[1] & 0xF6 == 0xF0 { self = .aac }
        else if bytes.count > 1, bytes[0] == 0xFF, bytes[1] & 0xE0 == 0xE0 { self = .mp3 }
        else { return nil }
    }

    init?(mimeType: String) {
        switch mimeType.lowercased().split(separator: ";").first.map({ $0.trimmingCharacters(in: .whitespaces) }) ?? "" {
        case "audio/mpeg", "audio/mp3": self = .mp3
        case "audio/mp4", "audio/x-m4a", "audio/m4a", "audio/mp4a-latm", "video/mp4": self = .mp4
        case "audio/flac", "audio/x-flac": self = .flac
        case "audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave": self = .wave
        case "audio/aac", "audio/aacp": self = .aac
        case "audio/ogg", "audio/opus": self = .ogg
        case "audio/webm", "video/webm": self = .webm
        default: return nil
        }
    }

    init?(fileExtension: String) {
        switch fileExtension.lowercased() {
        case "mp3": self = .mp3
        case "m4a", "m4s", "mp4": self = .mp4
        case "flac": self = .flac
        case "wav", "wave": self = .wave
        case "aac": self = .aac
        case "ogg", "opus", "oga": self = .ogg
        case "webm": self = .webm
        default: return nil
        }
    }

    var fileExtension: String {
        switch self {
        case .mp3: "mp3"
        case .mp4: "m4a"
        case .flac: "flac"
        case .wave: "wav"
        case .aac: "aac"
        case .ogg: "ogg"
        case .webm: "webm"
        }
    }
}
