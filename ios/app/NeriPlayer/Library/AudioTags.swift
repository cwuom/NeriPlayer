import Foundation
import ImageIO

/// 把歌名、歌手、歌词和封面写进音频文件，拷到别处也认得出来。MP3 用 ID3v2.4，FLAC 用 Vorbis 注释，M4A 用 iTunes 的格式
nonisolated enum AudioTags {
    struct Field: Sendable {
        var name: String
        var value: String
    }

    enum Problem: Error { case damaged, noSpace, replaced }

    /// 返回 false 表示这种文件装不下标签。先写好一份再整个换掉，中途退出不会弄坏原来的。
    /// 值是空的表示去掉那一项。`keepsRest` 用在用户自己的文件上：没提到的标签一项都不丢，做不到就不写。
    /// `isSame` 在换掉之前问一次，这个位置上已经是别的文件时就不换
    static func write(_ fields: [Field], cover: Data?, to url: URL, keepsRest: Bool = false, isSame: () -> Bool = { true }) throws -> Bool {
        let source = try FileHandle(forReadingFrom: url)
        defer { try? source.close() }
        let picture = cover.flatMap(Picture.init)
        guard let head = try source.read(upToCount: 12), head.count == 12 else { throw Problem.damaged }
        let result = switch Container(head) {
        case .flac: try flac(source, fields, picture, keepsRest)
        case .mp4: try mp4(source, fields, picture)
        case .mp3: try id3(source, fields, picture, keepsRest)
        case nil: Plan?.none
        }
        guard let plan = result else { return false }
        let staged = url.deletingLastPathComponent().appending(path: ".\(UUID().uuidString).tmp")
        defer { try? FileManager.default.removeItem(at: staged) }
        try write(plan, from: source, to: staged)
        guard isSame() else { throw Problem.replaced }
        _ = try FileManager.default.replaceItemAt(url, withItemAt: staged)
        return true
    }

    /// 写到一半被系统结束时，旁边会留下一份没写完的副本。启动时清掉；正在写的都是刚建的，不会碰到
    static func removeLeftovers(under folder: URL) {
        let keys: [URLResourceKey] = [.creationDateKey, .isRegularFileKey]
        guard let files = FileManager.default.enumerator(at: folder, includingPropertiesForKeys: keys) else { return }
        for case let url as URL in files {
            let name = url.lastPathComponent
            guard name.hasPrefix("."), name.hasSuffix(".tmp"), UUID(uuidString: String(name.dropFirst().dropLast(4))) != nil,
                  let values = try? url.resourceValues(forKeys: Set(keys)), values.isRegularFile == true,
                  let created = values.creationDate, created.timeIntervalSinceNow < -600
            else { continue }
            try? FileManager.default.removeItem(at: url)
        }
    }

    private enum Container {
        case flac, mp4, mp3

        init?(_ head: Data) {
            let bytes = [UInt8](head)
            if head.starts(with: Data("fLaC".utf8)) {
                self = .flac
            } else if bytes[4..<8].elementsEqual("ftyp".utf8) {
                self = .mp4
            } else if head.starts(with: Data("ID3".utf8)) || (bytes[0] == 0xff && bytes[1] & 0xe0 == 0xe0 && bytes[1] & 0x06 != 0) {
                // 后两位是 0 的是裸 AAC，前面加一段它的播放器不一定认
                self = .mp3
            } else {
                return nil
            }
        }
    }

    /// 文件里已经带着的歌词和封面各有多少字节
    struct Embedded: Equatable, Sendable {
        var lyricBytes = 0
        var coverBytes = 0
    }

    /// 写不进去的格式返回 nil，和 `write` 认的是同一批
    static func embedded(in url: URL) throws -> Embedded? {
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        guard let head = try file.read(upToCount: 12), head.count == 12, let container = Container(head) else { return nil }
        var found = Embedded()
        switch container {
        case .flac:
            for block in try flacBlocks(file).blocks {
                if block.type == 6 { found.coverBytes += Int(block.range.count) }
                guard block.type == 4 else { continue }
                guard let known = vorbisComments(try read(file, block.range.lowerBound, Int(block.range.count))) else { return nil }
                for entry in known.entries where isLyrics(entry.prefix { $0 != UInt8(ascii: "=") }) { found.lyricBytes += entry.count }
            }
        case .mp3:
            guard head.starts(with: Data("ID3".utf8)) else { return found }
            guard head[3] >= 3, head[5] & 0xc0 == 0, let frames = allID3Frames(try read(file, 10, synchsafe(head[6..<10])), version: head[3]) else { return nil }
            for frame in frames {
                if frame.name == "APIC" { found.coverBytes += frame.body.count }
                if frame.name == "USLT" || (frame.name == "TXXX" && isLyrics(Data((frameTitle(frame.body) ?? "").utf8))) { found.lyricBytes += frame.body.count }
            }
        case .mp4:
            guard let movie = try movie(file) else { return nil }
            // 每一项前面有 16 个字节的说明
            for item in movie.items {
                if item.type == "covr" { found.coverBytes += max(item.body.count - 16, 0) }
                if item.type == "©lyr" || (item.type == "----" && isLyrics(Data(freeformName(item.body).utf8))) { found.lyricBytes += max(item.body.count - 16, 0) }
            }
        }
        return found
    }

    /// 应用自己和安卓都会另外存几项歌词：带逐字时间的原文、翻译和音译。给别的播放器看的那一项里没有逐字，译文还夹在中间
    static func lyrics(in url: URL) throws -> (original: String?, translation: String?, romanization: String?) {
        let texts = try texts(in: url)
        let translation = ["LYRICS:TRANSLATION", "LYRICS_TRANSLATED", "NERI_LYRICS_TRANSLATED"].lazy.compactMap { texts[$0] }.first
        return (texts["NERI_LYRICS_ORIGINAL"], translation, texts["NERI_LYRICS_ROMANIZED"])
    }

    /// 歌词是从哪家来的，下载时记下的
    static func lyricSource(in url: URL) throws -> String? { try texts(in: url)["NERI_LYRICS_SOURCE"] }

    private static func texts(in url: URL) throws -> [String: String] {
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        var texts: [String: String] = [:]
        func add(_ name: String, _ value: Data, _ encoding: String.Encoding = .utf8) {
            // 有的软件在末尾留着结束符。空行和换行是歌词里的，写回去时要原样
            guard let text = String(data: value, encoding: encoding)?.trimmingCharacters(in: ["\0"]), !text.allSatisfy(\.isWhitespace) else { return }
            texts[name.uppercased()] = text
        }
        guard let head = try file.read(upToCount: 12), head.count == 12, let container = Container(head) else { return [:] }
        switch container {
        case .flac:
            for block in try flacBlocks(file).blocks where block.type == 4 {
                for entry in vorbisComments(try read(file, block.range.lowerBound, Int(block.range.count)))?.entries ?? [] {
                    let name = entry.prefix { $0 != UInt8(ascii: "=") }
                    add(String(decoding: name, as: UTF8.self), entry.dropFirst(name.count + 1))
                }
            }
        case .mp3:
            guard head.starts(with: Data("ID3".utf8)), head[3] >= 3, head[5] & 0xc0 == 0 else { break }
            for frame in allID3Frames(try read(file, 10, synchsafe(head[6..<10])), version: head[3]) ?? [] {
                // 歌词那一项在编码后面多三个字母的语言，翻译靠名字和原文分开
                let isLyrics = frame.name == "USLT"
                guard isLyrics || frame.name == "TXXX", let (name, value, encoding) = titledText(isLyrics ? frame.body.prefix(1) + frame.body.dropFirst(4) : frame.body) else { continue }
                add(isLyrics ? "LYRICS:\(name)" : name, value, encoding)
            }
        case .mp4:
            for item in try movie(file)?.items ?? [] where item.type == "----" {
                // 前面八个字节说明是什么类型
                if let value = children(item.body)?.first(where: { $0.type == "data" }) { add(freeformName(item.body), value.body.dropFirst(8)) }
            }
        }
        return texts
    }

    /// 只算原文，译文和音译单独一项的不算有歌词
    private static func isLyrics(_ name: Data) -> Bool {
        ["LYRICS", "UNSYNCEDLYRICS", "SYNCEDLYRICS"].contains(String(decoding: name, as: UTF8.self).uppercased())
    }

    /// 新文件由几段拼成：自己写的内容，或者原文件里照搬的一段
    private struct Plan {
        enum Part {
            case bytes(Data)
            case copy(Range<UInt64>)
        }
        var parts: [Part]
    }

    private static func write(_ plan: Plan, from source: FileHandle, to url: URL) throws {
        guard FileManager.default.createFile(atPath: url.path, contents: nil) else { throw Problem.noSpace }
        let target = try FileHandle(forWritingTo: url)
        defer { try? target.close() }
        for part in plan.parts {
            switch part {
            case .bytes(let data): try target.write(contentsOf: data)
            case .copy(let range):
                try source.seek(toOffset: range.lowerBound)
                var left = range.upperBound - range.lowerBound
                while left > 0 {
                    try autoreleasepool {
                        guard let chunk = try source.read(upToCount: Int(min(left, 1 << 20))), !chunk.isEmpty else { throw Problem.damaged }
                        try target.write(contentsOf: chunk)
                        left -= UInt64(chunk.count)
                    }
                }
            }
        }
    }

    private static func read(_ file: FileHandle, _ offset: UInt64, _ count: Int) throws -> Data {
        try file.seek(toOffset: offset)
        guard let data = try file.read(upToCount: count), data.count == count else { throw Problem.damaged }
        return data
    }

    private struct Picture {
        let data: Data
        let isPNG: Bool
        var mime: String { isPNG ? "image/png" : "image/jpeg" }

        /// 标签里只能放这两种图
        init?(_ data: Data) {
            if data.starts(with: [0xff, 0xd8, 0xff]) { isPNG = false } else if data.starts(with: [0x89, 0x50, 0x4e, 0x47]) { isPNG = true } else { return nil }
            self.data = data
        }

        var size: (width: UInt32, height: UInt32) {
            guard let source = CGImageSourceCreateWithData(data as CFData, nil),
                  let info = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
                  let width = info[kCGImagePropertyPixelWidth] as? Int, let height = info[kCGImagePropertyPixelHeight] as? Int
            else { return (0, 0) }
            return (UInt32(width), UInt32(height))
        }
    }

    // MARK: MP3

    private static let id3Frames = ["TITLE": "TIT2", "ARTIST": "TPE1", "ALBUM": "TALB", "ALBUMARTIST": "TPE2"]
    /// 平台自己写的这些没有更好的来源，留着
    private static let keptFrames: Set<String> = ["TRCK", "TPOS", "TCON", "TDRC", "TYER", "TSRC", "TCOM", "TEXT", "TBPM"]

    private static func id3(_ file: FileHandle, _ fields: [Field], _ picture: Picture?, _ keepsRest: Bool) throws -> Plan? {
        let total = try file.seekToEnd()
        var audio: UInt64 = 0
        var kept: [(name: String, body: Data)] = []
        let head = try read(file, 0, 10)
        if head.starts(with: Data("ID3".utf8)) {
            let size = synchsafe(head[6..<10])
            audio = 10 + UInt64(size) + (head[5] & 0x10 != 0 ? 10 : 0)
            guard audio < total else { throw Problem.damaged }
            let isPlain = head[3] >= 3 && head[5] & 0xc0 == 0
            if keepsRest {
                guard isPlain, let all = allID3Frames(try read(file, 10, size), version: head[3]) else { return nil }
                let replacesCover = replacedCover(all.map { $0.name == "APIC" ? id3PictureKind($0.body) : nil })
                kept = all.enumerated().filter { index, frame in frame.name == "APIC" ? picture == nil || !replacesCover.contains(index) : !isReplaced(frame, by: fields) }.map(\.element)
            } else if isPlain {
                kept = keptID3Frames(try read(file, 10, size), version: head[3])
            }
        }
        var frames = Data()
        func add(_ name: String, _ body: Data) {
            frames += Data(name.utf8) + synchsafe(body.count) + Data([0, 0]) + body
        }
        // 编码 3 是 UTF-8
        for field in fields where !field.value.isEmpty {
            let text = Data(field.value.utf8)
            if let name = id3Frames[field.name] {
                add(name, Data([3]) + text)
            } else if field.name == "LYRICS" {
                add("USLT", Data([3]) + Data("und".utf8) + Data([0]) + text)
            } else if field.name.hasPrefix("LYRICS:") {
                add("USLT", Data([3]) + Data("und".utf8) + Data(field.name.dropFirst(7).utf8) + Data([0]) + text)
            } else {
                add("TXXX", Data([3]) + Data(field.name.utf8) + Data([0]) + text)
            }
        }
        if let picture { add("APIC", Data([3]) + Data(picture.mime.utf8) + Data([0, 3, 0]) + picture.data) }
        for frame in kept { add(frame.name, frame.body) }
        // 留一点空，以后改几个字不用整个重写
        frames += Data(count: 1024)
        return Plan(parts: [.bytes(Data("ID3".utf8) + Data([4, 0, 0]) + synchsafe(frames.count) + frames), .copy(audio..<total)])
    }

    private static func keptID3Frames(_ data: Data, version: UInt8) -> [(String, Data)] {
        var found: [(String, Data)] = []
        var offset = data.startIndex
        while offset + 10 <= data.endIndex, data[offset] != 0 {
            let name = String(decoding: data[offset..<offset + 4], as: UTF8.self)
            let sizeBytes = data[offset + 4..<offset + 8]
            let size = version == 3 ? sizeBytes.reduce(0) { $0 << 8 | Int($1) } : synchsafe(sizeBytes)
            guard size > 0, offset + 10 + size <= data.endIndex else { break }
            // 压缩或加密过的不碰
            if keptFrames.contains(name), data[offset + 9] == 0 { found.append((name, Data(data[offset + 10..<offset + 10 + size]))) }
            offset += 10 + size
        }
        return found
    }

    /// 换到 2.4 版以后改了名字的
    private static let renamedFrames = ["TYER": "TDRC", "TORY": "TDOR"]

    /// 有一项读不明白就返回 nil，免得写回去时把它弄丢
    private static func allID3Frames(_ data: Data, version: UInt8) -> [(name: String, body: Data)]? {
        if version == 3 { return allID3Frames(data, hasPlainSizes: true) }
        // 旧的 iTunes 写 2.4 版时，长度还按 2.3 版的写法
        return allID3Frames(data, hasPlainSizes: false) ?? allID3Frames(data, hasPlainSizes: true)
    }

    private static func allID3Frames(_ data: Data, hasPlainSizes: Bool) -> [(name: String, body: Data)]? {
        var found: [(name: String, body: Data)] = []
        var offset = data.startIndex
        while offset + 10 <= data.endIndex, data[offset] != 0 {
            let label = data[offset..<offset + 4], sizeBytes = data[offset + 4..<offset + 8]
            guard label.allSatisfy({ 0x41...0x5a ~= $0 || 0x30...0x39 ~= $0 }), hasPlainSizes || sizeBytes.allSatisfy({ $0 < 0x80 }) else { return nil }
            let name = String(decoding: label, as: UTF8.self)
            let size = hasPlainSizes ? sizeBytes.reduce(0) { $0 << 8 | Int($1) } : synchsafe(sizeBytes)
            guard offset + 10 + size <= data.endIndex, data[offset + 9] == 0 else { return nil }
            if size > 0 { found.append((renamedFrames[name] ?? name, Data(data[offset + 10..<offset + 10 + size]))) }
            offset += 10 + size
        }
        // 后面应该全是留白。不是的话，多半是某一项的长度读错了，跳到了别处
        guard data[offset...].allSatisfy({ $0 == 0 }) else { return nil }
        return found
    }

    /// 换封面时要拿掉哪几张：标明是正面封面的；一张都没标的话，拿掉第一张。封底和内页留着
    private static func replacedCover(_ kinds: [UInt32?]) -> Set<Int> {
        let covers = kinds.indices.filter { kinds[$0] == frontCover }
        return Set(covers.isEmpty ? Array(kinds.indices.filter { kinds[$0] != nil }.prefix(1)) : covers)
    }

    private static let frontCover: UInt32 = 3

    /// 编码一个字节，接着是以 0 结尾的图片格式，再后面一个字节说明是哪种图
    private static func id3PictureKind(_ body: Data) -> UInt32 {
        guard let end = body.dropFirst().firstIndex(of: 0), end + 1 < body.endIndex else { return 0 }
        return UInt32(body[end + 1])
    }

    private static func isReplaced(_ frame: (name: String, body: Data), by fields: [Field]) -> Bool {
        switch frame.name {
        case "USLT":
            // 翻译单独占一项。没要改翻译时，换原文不能把它也去掉
            if lyricTitle(frame.body)?.caseInsensitiveCompare("TRANSLATION") == .orderedSame {
                fields.contains { $0.name == "LYRICS:TRANSLATION" }
            } else {
                fields.contains { $0.name == "LYRICS" }
            }
        case "TXXX": fields.contains { frameTitle(frame.body)?.caseInsensitiveCompare($0.name) == .orderedSame }
        default: fields.contains { id3Frames[$0.name] == frame.name }
        }
    }

    /// 歌词在编码后面还有三个字母的语言，再后面才是名字
    private static func lyricTitle(_ body: Data) -> String? { body.count > 4 ? frameTitle(body.prefix(1) + body.dropFirst(4)) : nil }

    /// 自定义文字开头是它的名字，编码有四种
    private static func frameTitle(_ body: Data) -> String? { titledText(body)?.title }

    /// 名字后面隔着一个零（UTF-16 是两个）就是内容
    private static func titledText(_ body: Data) -> (title: String, value: Data, encoding: String.Encoding)? {
        guard let kind = body.first else { return nil }
        let rest = Data(body.dropFirst()), isWide = kind != 0 && kind != 3
        var end = 0
        if isWide {
            while end + 1 < rest.count, rest[end] != 0 || rest[end + 1] != 0 { end += 2 }
        } else {
            end = rest.prefix { $0 != 0 }.count
        }
        let encoding: String.Encoding = switch kind { case 0: .isoLatin1; case 3: .utf8; case 1: .utf16; default: .utf16BigEndian }
        return String(data: Data(rest.prefix(end)), encoding: encoding).map { ($0, Data(rest.dropFirst(end + (isWide ? 2 : 1))), encoding) }
    }

    private static func synchsafe(_ bytes: Data) -> Int { bytes.reduce(0) { $0 << 7 | Int($1 & 0x7f) } }
    private static func synchsafe(_ value: Int) -> Data { Data([21, 14, 7, 0].map { UInt8(value >> $0 & 0x7f) }) }

    // MARK: FLAC

    /// 每一块的内容在文件的哪一段，声音从哪里开始
    private static func flacBlocks(_ file: FileHandle) throws -> (blocks: [(type: UInt8, range: Range<UInt64>)], audio: UInt64) {
        let total = try file.seekToEnd()
        var offset: UInt64 = 4
        var blocks: [(type: UInt8, range: Range<UInt64>)] = []
        while true {
            let header = try read(file, offset, 4)
            let end = offset + 4 + header.dropFirst().reduce(0) { $0 << 8 | UInt64($1) }
            guard end <= total else { throw Problem.damaged }
            blocks.append((header[0] & 0x7f, offset + 4..<end))
            offset = end
            if header[0] & 0x80 != 0 { return (blocks, offset) }
        }
    }

    private static func flac(_ file: FileHandle, _ fields: [Field], _ picture: Picture?, _ keepsRest: Bool) throws -> Plan? {
        let total = try file.seekToEnd()
        let layout = try flacBlocks(file)
        // 1 是空白占位，4 是文字标签，6 是图片
        var blocks: [(type: UInt8, body: Data)] = try layout.blocks.filter { $0.type != 1 }
            .map { ($0.type, try read(file, $0.range.lowerBound, Int($0.range.count))) }
        if picture != nil {
            let replaced = replacedCover(blocks.map { $0.type == 6 ? $0.body.prefix(4).reduce(0) { $0 << 8 | UInt32($1) } : nil })
            blocks = blocks.enumerated().filter { !replaced.contains($0.offset) }.map(\.element)
        }
        var old = (vendor: Data("NeriPlayer".utf8), entries: [Data]())
        if let block = blocks.first(where: { $0.type == 4 }) {
            if let known = vorbisComments(block.body) { old = known } else if keepsRest { return nil }
        }
        let written = Set(fields.map(\.name))
        // 老文件里的文字不一定是 UTF-8，没提到的原样抄回去，不解开再编码
        let kept = old.entries.filter { !written.contains(String(decoding: $0.prefix { $0 != UInt8(ascii: "=") }, as: UTF8.self).uppercased()) }
        let entries = kept + fields.filter { !$0.value.isEmpty }.map { Data("\($0.name)=\($0.value)".utf8) }
        var comments = little(old.vendor.count) + old.vendor + little(entries.count)
        for entry in entries { comments += little(entry.count) + entry }
        blocks.removeAll { $0.type == 4 }
        blocks.insert((4, comments), at: min(1, blocks.count))
        if let picture {
            let size = picture.size
            var body = big(frontCover) + big(UInt32(picture.mime.utf8.count)) + Data(picture.mime.utf8)
            body += big(0) + big(size.width) + big(size.height) + big(24) + big(0) + big(UInt32(picture.data.count)) + picture.data
            // 长度只有三个字节，超过 16 MB 的图放不进去
            guard body.count < 1 << 24 else { return nil }
            blocks.insert((6, body), at: min(2, blocks.count))
        }
        blocks.append((1, Data(count: 1024)))
        var head = Data("fLaC".utf8)
        for (index, block) in blocks.enumerated() {
            guard block.body.count < 1 << 24 else { return nil }
            head.append(block.type | (index == blocks.count - 1 ? 0x80 : 0))
            head += big(UInt32(block.body.count)).dropFirst()
            head += block.body
        }
        return Plan(parts: [.bytes(head), .copy(layout.audio..<total)])
    }

    /// 有一条读不全就返回 nil
    private static func vorbisComments(_ data: Data) -> (vendor: Data, entries: [Data])? {
        var offset = data.startIndex
        func next() -> Data? {
            guard offset + 4 <= data.endIndex else { return nil }
            let length = data[offset..<offset + 4].reversed().reduce(0) { $0 << 8 | Int($1) }
            guard offset + 4 + length <= data.endIndex else { return nil }
            defer { offset += 4 + length }
            return Data(data[offset + 4..<offset + 4 + length])
        }
        guard let vendor = next(), offset + 4 <= data.endIndex else { return nil }
        let count = data[offset..<offset + 4].reversed().reduce(0) { $0 << 8 | Int($1) }
        offset += 4
        var entries: [Data] = []
        while entries.count < count {
            guard let entry = next() else { return nil }
            entries.append(entry)
        }
        return (vendor, entries)
    }

    private static func little(_ value: Int) -> Data { withUnsafeBytes(of: UInt32(value).littleEndian) { Data($0) } }
    private static func big(_ value: UInt32) -> Data { withUnsafeBytes(of: value.bigEndian) { Data($0) } }

    // MARK: M4A

    private static let atoms = ["TITLE": "©nam", "ARTIST": "©ART", "ALBUM": "©alb", "ALBUMARTIST": "aART", "LYRICS": "©lyr"]
    private static let maxHeader = 32 << 20

    /// 文件头拆开以后的样子，歌名、歌词和封面都在 `items` 里
    private struct Movie {
        var range: Range<UInt64>
        var boxes: [Box]
        var userData: [Box]
        var items: [Box]
    }

    private static func movie(_ file: FileHandle) throws -> Movie? {
        let total = try file.seekToEnd()
        var offset: UInt64 = 0
        var moov: Range<UInt64>?
        var seen: [String] = []
        while offset + 8 <= total {
            let header = try read(file, offset, 8)
            var size = UInt64(number(header, 0))
            if size == 1 { size = try read(file, offset + 8, 8).reduce(0) { $0 << 8 | UInt64($1) } } else if size == 0 { size = total - offset }
            guard size >= 8, offset + size <= total else { throw Problem.damaged }
            let type = name(header, 4)
            seen.append(type)
            if type == "moov" {
                // 用八个字节记长度的文件头没见过，不冒险
                guard number(header, 0) > 1 else { return nil }
                moov = offset..<offset + size
                break
            }
            offset += size
        }
        // 索引在文件头前面时里面存的位置会跟着变，少见，不冒险改
        guard let moov, !seen.contains("sidx"), moov.count <= maxHeader else { return nil }
        let body = try read(file, moov.lowerBound, Int(moov.count)).dropFirst(8)
        // 有一格读不明白就整个不写，写回去会把它弄丢
        guard let boxes = children(Data(body)) else { return nil }
        guard var userData = boxes.first(where: { $0.type == "udta" }).map({ children($0.body) }) ?? [] else { return nil }
        var items: [Box] = []
        if let old = userData.firstIndex(where: { $0.type == "meta" }) {
            let meta = userData[old].body
            // 有的写法没有开头四个字节的版本号
            guard let inner = children(meta.count >= 8 && name(meta, 4) == "hdlr" ? meta : Data(meta.dropFirst(4))) else { return nil }
            if let list = inner.first(where: { $0.type == "ilst" }) {
                guard let known = children(list.body) else { return nil }
                items = known
            }
            userData.remove(at: old)
        }
        return Movie(range: moov, boxes: boxes, userData: userData, items: items)
    }

    private static func mp4(_ file: FileHandle, _ fields: [Field], _ picture: Picture?) throws -> Plan? {
        guard let movie = try movie(file) else { return nil }
        let total = try file.seekToEnd(), moov = movie.range
        var (boxes, userData, items) = (movie.boxes, movie.userData, movie.items)
        let replaced = Set(fields.compactMap { atoms[$0.name] } + (picture == nil ? [] : ["covr"]))
        let freeform = Set(fields.map(\.name))
        items.removeAll { replaced.contains($0.type) || ($0.type == "----" && freeform.contains(freeformName($0.body))) }
        for field in fields where !field.value.isEmpty {
            let value = box("data", big(1) + big(0) + Data(field.value.utf8))
            if let atom = atoms[field.name] {
                items.append(Box(type: atom, body: value))
            } else {
                let mean = box("mean", big(0) + Data("com.apple.iTunes".utf8)), key = box("name", big(0) + Data(field.name.utf8))
                items.append(Box(type: "----", body: mean + key + value))
            }
        }
        if let picture { items.append(Box(type: "covr", body: box("data", big(picture.isPNG ? 14 : 13) + big(0) + picture.data))) }
        let handler = box("hdlr", big(0) + big(0) + Data("mdirappl".utf8) + Data(count: 9))
        let list = box("ilst", items.reduce(into: Data()) { $0 += box($1.type, $1.body) })
        userData.append(Box(type: "meta", body: big(0) + handler + list))
        let packed = Box(type: "udta", body: userData.reduce(into: Data()) { $0 += box($1.type, $1.body) })
        if let udta = boxes.firstIndex(where: { $0.type == "udta" }) { boxes[udta] = packed } else { boxes.append(packed) }
        let size = boxes.reduce(8) { $0 + 8 + $1.body.count }
        let growth = Int64(size) - Int64(moov.count)
        // 声音数据排在文件头后面时，它在文件里的位置整个往后挪了
        for index in boxes.indices where boxes[index].type == "trak" {
            guard let shifted = shiftChunks(boxes[index].body, past: moov.upperBound, by: growth) else { return nil }
            boxes[index].body = shifted
        }
        let head = box("moov", boxes.reduce(into: Data()) { $0 += box($1.type, $1.body) })
        guard let tail = try shiftFragments(file, moov.upperBound..<total, by: growth) else { return nil }
        return Plan(parts: [.copy(0..<moov.lowerBound), .bytes(head)] + tail)
    }

    /// 分段的文件每一段都可能写着自己在文件里的绝对位置（ffmpeg 默认就这么写），末尾的索引也是，要跟着挪，
    /// 不然声音全错位。看不明白时返回 nil
    private static func shiftFragments(_ file: FileHandle, _ range: Range<UInt64>, by growth: Int64) throws -> [Plan.Part]? {
        var parts: [Plan.Part] = []
        var copied = range.lowerBound, offset = range.lowerBound
        func shift(_ data: Data, _ index: Int, width: Int, at place: UInt64) -> Bool {
            guard data.count >= index + width else { return false }
            let old = data[data.startIndex + index..<data.startIndex + index + width].reduce(0) { $0 << 8 | UInt64($1) }
            guard old >= range.lowerBound else { return true }
            guard old <= range.upperBound else { return false }
            let new = UInt64(Int64(old) + growth)
            guard width == 8 || new <= UInt64(UInt32.max) else { return false }
            parts.append(.copy(copied..<place))
            parts.append(.bytes(Data((0..<width).map { UInt8(truncatingIfNeeded: new >> UInt64((width - 1 - $0) * 8)) })))
            copied = place + UInt64(width)
            return true
        }
        while growth != 0, offset + 8 <= range.upperBound {
            let header = try read(file, offset, 8)
            var size = UInt64(number(header, 0)), lead: UInt64 = 8
            if size == 1 { (size, lead) = (try read(file, offset + 8, 8).reduce(0) { $0 << 8 | UInt64($1) }, 16) } else if size == 0 { size = range.upperBound - offset }
            // 末尾多出来的几个字节不是盒子，照抄就行
            guard size >= lead, size <= range.upperBound - offset else { break }
            let type = name(header, 4)
            if type == "moof" || type == "mfra" {
                guard size <= maxHeader, let inner = children(try read(file, offset + lead, Int(size - lead))) else { return nil }
                for box in inner where box.type == "traf" {
                    guard let fields = children(box.body) else { return nil }
                    for field in fields where field.type == "tfhd" && number(field.body, 0) & 1 != 0 {
                        guard shift(field.body, 8, width: 8, at: offset + lead + UInt64(box.at + field.at + 8)) else { return nil }
                    }
                }
                for box in inner where box.type == "tfra" {
                    let wide = box.body.first == 1, sizes = number(box.body, 8), count = Int(number(box.body, 12))
                    let step = (wide ? 16 : 8) + 3 + Int(sizes >> 4 & 3) + Int(sizes >> 2 & 3) + Int(sizes & 3)
                    guard box.body.count >= 16 + count * step else { return nil }
                    for index in 0..<count {
                        let at = 16 + index * step + (wide ? 8 : 4)
                        guard shift(box.body, at, width: wide ? 8 : 4, at: offset + lead + UInt64(box.at + at)) else { return nil }
                    }
                }
            }
            offset += size
        }
        return parts + [.copy(copied..<range.upperBound)]
    }

    private struct Box {
        var type: String
        var body: Data
        /// 内容在上一层里从第几个字节开始
        var at = 0
    }

    /// 有读不明白的就返回 nil；末尾补的几个零不算
    private static func children(_ data: Data) -> [Box]? {
        var found: [Box] = []
        var offset = 0
        while offset + 8 <= data.count {
            let size = Int(number(data, offset))
            guard size >= 8, offset + size <= data.count else { break }
            found.append(Box(type: name(data, offset + 4), body: Data(data[data.startIndex + offset + 8..<data.startIndex + offset + size]), at: offset + 8))
            offset += size
        }
        return data.dropFirst(offset).allSatisfy { $0 == 0 } ? found : nil
    }

    /// trak › mdia › minf › stbl › stco/co64。32 位放不下时返回 nil
    private static func shiftChunks(_ data: Data, past limit: UInt64, by growth: Int64, path: [String] = ["mdia", "minf", "stbl"]) -> Data? {
        guard let boxes = children(data) else { return nil }
        var result = Data()
        for var child in boxes {
            if child.type == path.first {
                guard let inner = shiftChunks(child.body, past: limit, by: growth, path: Array(path.dropFirst())) else { return nil }
                child.body = inner
            } else if path.isEmpty, child.type == "stco" || child.type == "co64" {
                let width = child.type == "stco" ? 4 : 8, count = Int(number(child.body, 4))
                guard child.body.count >= 8 + count * width else { return nil }
                for index in 0..<count {
                    let at = child.body.startIndex + 8 + index * width
                    let old = child.body[at..<at + width].reduce(0) { $0 << 8 | UInt64($1) }
                    guard old >= limit else { continue }
                    let new = UInt64(Int64(old) + growth)
                    guard width == 8 || new <= UInt64(UInt32.max) else { return nil }
                    for byte in 0..<width { child.body[at + byte] = UInt8(truncatingIfNeeded: new >> UInt64((width - 1 - byte) * 8)) }
                }
            }
            result += box(child.type, child.body)
        }
        return result
    }

    private static func freeformName(_ data: Data) -> String {
        children(data)?.first { $0.type == "name" }.map { String(decoding: $0.body.dropFirst(4), as: UTF8.self) } ?? ""
    }

    private static func box(_ type: String, _ body: Data) -> Data {
        big(UInt32(body.count + 8)) + type.data(using: .isoLatin1)! + body
    }

    private static func number(_ data: Data, _ offset: Int) -> UInt32 {
        guard data.count >= offset + 4 else { return 0 }
        let at = data.startIndex + offset
        return data[at..<at + 4].reduce(0) { $0 << 8 | UInt32($1) }
    }

    /// “©nam”这样的名字里有个不是 ASCII 的字节
    private static func name(_ data: Data, _ offset: Int) -> String {
        guard data.count >= offset + 4 else { return "" }
        let at = data.startIndex + offset
        return String(data: data[at..<at + 4], encoding: .isoLatin1) ?? ""
    }
}
