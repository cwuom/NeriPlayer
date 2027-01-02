import AudioToolbox
import Foundation

/// 从哪里读一首歌的声音
nonisolated enum SongSource: Sendable {
    /// `key` 是在线歌曲完整缓存以后的缓存键，名字要和边下边放时一样
    case file(URL, key: String? = nil)
    /// 正在边下边放的歌，读的是播放器已经下载的那一份
    case stream(StreamLoader)

    /// 同一份声音得到同样的名字，换了音质或文件就不一样
    func identity() -> String? {
        switch self {
        case .file(let url, let key):
            guard let values = try? url.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey]), let size = values.fileSize else { return nil }
            if let key { return "\(key)|\(size)" }
            return "\(url.lastPathComponent)|\(size)|\(Int(values.contentModificationDate?.timeIntervalSince1970 ?? 0))"
        case .stream(let loader):
            return loader.availableLength.map { "\(loader.key)|\($0)" }
        }
    }
}

/// 把一首歌的任意一段解成原采样率的浮点。和播放器各读各的，互不影响
nonisolated final class SongDecoder {
    /// `unreachable` 是缺的部分一直下不来，文件本身没有问题
    enum Trouble: Error { case unsupported, interrupted, unreachable }

    /// 解出来的声音每秒多少帧
    let rate: Int

    /// 播放器在这种格式里跳转以后，说的位置可能和实际放的差一点，要先核对
    let mayMissJumps: Bool

    /// 每一段都多解一点再扔掉，MP3 和 AAC 开头的几帧要靠前面的数据才准
    private static let preroll = 8192

    private let reader: Reader
    private var audioFile: AudioFileID?
    private var file: ExtAudioFileRef?
    private let isMono: Bool
    /// 文件自己记的采样率，和解出来的不一定一样，跳转要按它算
    private let fileRate: Double
    private var position: Int64 = -1
    private var spare = [Float](repeating: 0, count: 16_384)

    /// 打开和读取都可能停下来等下载，这时 `isInterrupted` 为真就放弃。`rate` 为空时用文件自己的采样率
    init(_ source: SongSource, rate: Int? = nil, isInterrupted: @escaping () -> Bool) throws {
        reader = try Reader(source, isInterrupted)
        let info = Unmanaged.passUnretained(reader).toOpaque()
        let status = AudioFileOpenWithCallbacks(info, { info, at, count, buffer, actual in
            Unmanaged<Reader>.fromOpaque(info).takeUnretainedValue().read(at, Int(count), buffer, actual)
        }, nil, { info in Unmanaged<Reader>.fromOpaque(info).takeUnretainedValue().length }, nil, reader.isUnpacked ? kAudioFileCAFType : source.typeHint, &audioFile)
        guard status == noErr, let audioFile else { throw reader.trouble ?? .unsupported }
        var opened: ExtAudioFileRef?
        guard ExtAudioFileWrapAudioFileID(audioFile, false, &opened) == noErr, let opened else {
            AudioFileClose(audioFile)
            throw reader.trouble ?? .unsupported
        }
        file = opened
        var format = AudioStreamBasicDescription(), size = UInt32(MemoryLayout<AudioStreamBasicDescription>.size)
        ExtAudioFileGetProperty(opened, kExtAudioFileProperty_FileDataFormat, &size, &format)
        let channels = format.mChannelsPerFrame
        isMono = channels == 1
        fileRate = format.mSampleRate
        mayMissJumps = [kAudioFormatMPEGLayer3, kAudioFormatMPEGLayer2, kAudioFormatFLAC].contains(format.mFormatID)
        self.rate = rate ?? Int(format.mSampleRate)
        var client = AudioStreamBasicDescription(
            mSampleRate: Double(self.rate), mFormatID: kAudioFormatLinearPCM, mFormatFlags: kAudioFormatFlagsNativeFloatPacked,
            mBytesPerPacket: 4 * channels, mFramesPerPacket: 1, mBytesPerFrame: 4 * channels, mChannelsPerFrame: channels, mBitsPerChannel: 32, mReserved: 0
        )
        guard channels == 1 || channels == 2,
              ExtAudioFileSetProperty(opened, kExtAudioFileProperty_ClientDataFormat, size, &client) == noErr
        else {
            close()
            throw reader.trouble ?? .unsupported
        }
    }

    deinit { close() }

    private func close() {
        if let file { ExtAudioFileDispose(file) }
        if let audioFile { AudioFileClose(audioFile) }
        file = nil
        audioFile = nil
    }

    /// 从第 `frame` 帧起读 `count` 帧双声道，开头之前和结尾之后补零。返回最后一个真的有声音的位置
    func read(from frame: Int64, count: Int, into target: UnsafeMutablePointer<Float>) throws -> Int {
        target.update(repeating: 0, count: count * 2)
        let lead = Int(min(Int64(count), max(0, -frame)))
        let start = frame + Int64(lead)
        guard lead < count, let file else { return 0 }
        if position != start {
            position = max(0, start - Int64(Self.preroll))
            try check(ExtAudioFileSeek(file, Int64((Double(position) * fileRate / Double(rate)).rounded())))
            while position < start { if try pull(into: nil, Int(start - position)) == 0 { return 0 } }
        }
        var filled = lead
        while filled < count {
            let part = try pull(into: target + filled * 2, count - filled)
            if part == 0 { break }
            filled += part
        }
        return filled > lead ? filled : 0
    }

    private func pull(into target: UnsafeMutablePointer<Float>?, _ wanted: Int) throws -> Int {
        guard let file else { return 0 }
        let channels = isMono ? 1 : 2
        var frames = UInt32(min(wanted, spare.count / 2))
        let status = spare.withUnsafeMutableBytes { bytes in
            var list = AudioBufferList(mNumberBuffers: 1, mBuffers: .init(mNumberChannels: UInt32(channels), mDataByteSize: frames * 4 * UInt32(channels), mData: bytes.baseAddress))
            return ExtAudioFileRead(file, &frames, &list)
        }
        do { try check(status) } catch {
            position = -1
            throw error
        }
        let count = Int(frames)
        if let target {
            if isMono {
                for index in 0..<count { target[2 * index] = spare[index]; target[2 * index + 1] = spare[index] }
            } else {
                spare.withUnsafeBufferPointer { target.update(from: $0.baseAddress!, count: count * 2) }
            }
        }
        position += Int64(count)
        return count
    }

    private func check(_ status: OSStatus) throws {
        if let trouble = reader.trouble {
            position = -1
            reader.trouble = nil
            throw trouble
        }
        guard status == noErr else { throw Trouble.unsupported }
    }

    private final class Reader {
        private let source: SongSource
        private let isInterrupted: () -> Bool
        private let handle: FileHandle?
        let length: Int64
        /// 播放器拿到的是拆开的 FLAC，这里读同一份，位置一定对得上，跳到后面也不用等前面下完
        let isUnpacked: Bool
        /// 不是解码出错，是没读到
        var trouble: Trouble?

        init(_ source: SongSource, _ isInterrupted: @escaping () -> Bool) throws {
            self.source = source
            self.isInterrupted = isInterrupted
            switch source {
            case .file(let url, _):
                isUnpacked = false
                handle = try FileHandle(forReadingFrom: url)
                length = Int64(try handle?.seekToEnd() ?? 0)
            case .stream(let loader):
                handle = nil
                guard let known = loader.availableLength else { throw loader.isUnreadable ? Trouble.unsupported : .interrupted }
                let unpacked = loader.unpackedLength
                isUnpacked = unpacked != nil
                length = unpacked ?? known
            }
        }

        deinit { try? handle?.close() }

        func read(_ at: Int64, _ count: Int, _ buffer: UnsafeMutableRawPointer, _ actual: UnsafeMutablePointer<UInt32>) -> OSStatus {
            actual.pointee = 0
            let wanted = Int(min(Int64(count), length - at))
            guard wanted > 0 else { return at >= length ? kAudioFileEndOfFileError : noErr }
            switch source {
            case .file:
                let got = pread(handle?.fileDescriptor ?? -1, buffer, wanted, off_t(at))
                guard got > 0 else { return kAudioFileInvalidFileError }
                actual.pointee = UInt32(got)
            case .stream(let loader):
                while true {
                    switch loader.answer(at: at, count: wanted, isUnpacked: isUnpacked, asks: true) {
                    case .ready(let data) where data.count == wanted:
                        data.copyBytes(to: buffer.assumingMemoryBound(to: UInt8.self), count: wanted)
                        actual.pointee = UInt32(wanted)
                        return noErr
                    // 比打开时短了，是换过内容的，再等也对不上
                    case .ready, .damaged: trouble = .unsupported
                    case .unreachable: trouble = .unreachable
                    case .coming: break
                    }
                    if isInterrupted() { trouble = .interrupted }
                    if trouble != nil { return kAudioFileOperationNotSupportedError }
                    Thread.sleep(forTimeInterval: 0.04)
                }
            }
            return noErr
        }
    }
}

private nonisolated extension SongSource {
    var typeHint: AudioFileTypeID {
        let name = switch self {
        case .file(let url, _): url.pathExtension.lowercased()
        case .stream(let loader): loader.fileExtension.lowercased()
        }
        return switch name {
        case "mp3": kAudioFileMP3Type
        case "m4a", "m4s", "mp4": kAudioFileM4AType
        case "flac": kAudioFileFLACType
        case "wav": kAudioFileWAVEType
        default: 0
        }
    }
}
