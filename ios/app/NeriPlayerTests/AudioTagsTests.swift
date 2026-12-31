import AVFoundation
import NeriCore
import Testing
import UIKit
@testable import NeriPlayer

/// 写标签不能碰声音：写完后重新解码，和写之前逐个采样比
struct AudioTagsTests {
    private let scratch = Scratch()
    private var folder: URL { scratch.folder }
    private let fields = [
        AudioTags.Field(name: "TITLE", value: "晴天 ☀️"), .init(name: "ARTIST", value: "周杰伦"), .init(name: "ALBUM", value: "叶惠美"),
        .init(name: "ALBUMARTIST", value: "周杰伦"), .init(name: "LYRICS", value: "[00:01.00]故事的小黄花\n[00:03.00]从出生那年就飘着"),
        .init(name: "LYRICS:TRANSLATION", value: "[00:01.00]The little yellow flower"), .init(name: "NERI_STABLE_KEY", value: "186016|netease|")
    ]

    private var cover: Data {
        UIGraphicsImageRenderer(size: .init(width: 60, height: 60)).jpegData(withCompressionQuality: 0.8) { context in
            UIColor.systemTeal.setFill()
            context.fill(.init(x: 0, y: 0, width: 60, height: 60))
        }
    }

    private func tone(seconds: Double) -> AVAudioPCMBuffer {
        let format = AVAudioFormat(standardFormatWithSampleRate: 44_100, channels: 2)!
        let count = AVAudioFrameCount(seconds * 44_100)
        let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: count)!
        buffer.frameLength = count
        for channel in 0..<2 { for frame in 0..<Int(count) { buffer.floatChannelData![channel][frame] = sinf(Float(frame) * 0.05 * Float(channel + 1)) * 0.4 } }
        return buffer
    }

    private func make(_ name: String, _ format: AudioFormatID) throws -> URL {
        let url = folder.appending(path: name)
        let file = try AVAudioFile(forWriting: url, settings: [AVFormatIDKey: format, AVSampleRateKey: 44_100, AVNumberOfChannelsKey: 2])
        try file.write(from: tone(seconds: 6))
        return url
    }

    private func samples(_ url: URL) throws -> [Float] {
        let file = try AVAudioFile(forReading: url)
        let buffer = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: AVAudioFrameCount(file.length))!
        try file.read(into: buffer)
        return Array(UnsafeBufferPointer(start: buffer.floatChannelData![0], count: Int(buffer.frameLength)))
    }

    /// 系统读得出歌名、歌词和封面，声音一点没变；再写一遍也不会越来越大
    private func check(_ url: URL, source: String = #function) async throws {
        let before = try samples(url)
        #expect(before.count > 44_100)
        #expect(try AudioTags.write(fields, cover: cover, to: url))
        #expect(try samples(url) == before)

        let asset = AVURLAsset(url: url)
        let (duration, playable, common) = try await asset.load(.duration, .isPlayable, .metadata)
        #expect(playable)
        #expect(abs(duration.seconds - Double(before.count) / 44_100) < 0.1)
        func text(_ key: AVMetadataKey) async throws -> String? {
            for item in common where item.commonKey == key { return try await item.load(.stringValue) }
            return nil
        }
        #expect(try await text(.commonKeyTitle) == "晴天 ☀️")
        #expect(try await text(.commonKeyArtist) == "周杰伦")
        #expect(try await text(.commonKeyAlbumName) == "叶惠美")
        #expect(await LocalScanner.lyrics(at: url)?.lyric.contains("故事的小黄花") == true)
        var picture: Data?
        for item in common where item.commonKey == .commonKeyArtwork { picture = try await item.load(.dataValue) }
        #expect((picture ?? FlacPicture.read(from: url)) == cover)

        let size = try Data(contentsOf: url).count
        #expect(try AudioTags.write(fields, cover: cover, to: url))
        #expect(try Data(contentsOf: url).count == size)
        #expect(try samples(url) == before)
        #expect(try FileManager.default.contentsOfDirectory(atPath: folder.path).filter { $0.hasSuffix(".tmp") }.isEmpty)
    }

    @Test func flac() async throws { try await check(make("a.flac", kAudioFormatFLAC)) }

    @Test func m4aWithHeaderLast() async throws { try await check(make("a.m4a", kAudioFormatMPEG4AAC)) }

    /// 列表用的封面缩小过，全屏看时从文件里拿原来那张；自己换过封面的歌照旧看换上的
    @MainActor
    @Test func theBigPictureComesFromTheFile() async throws {
        let big = UIGraphicsImageRenderer(size: .init(width: 1_600, height: 1_600), format: { let format = UIGraphicsImageRendererFormat(); format.scale = 1; return format }())
            .jpegData(withCompressionQuality: 0.8) { $0.fill(.init(x: 0, y: 0, width: 800, height: 1_600)) }
        #expect(try AudioTags.write(fields, cover: big, to: make("big.m4a", kAudioFormatMPEG4AAC)))
        let covers = folder.appending(path: "covers")
        try FileManager.default.createDirectory(at: covers, withIntermediateDirectories: true)
        let core = MusicCore(
            config: CoreConfig(databasePath: folder.appending(path: "library.db").path, documentsPath: folder.path, downloadsPath: folder.path, syncPath: folder.path, syncCachePath: folder.path, deviceName: "test", mods: .app(support: folder)),
            vault: KeychainVault()
        )
        let found = await LocalScanner.scan(root: folder, covers: covers, known: [:])
        try await core.syncLocalFiles(changed: found.changed, existingPaths: found.paths, unreadSizes: [])
        let song = try #require(found.changed.first?.song), local = LocalLibrary(core: core, root: folder)
        let stored = try #require(UIImage(contentsOfFile: covers.appending(path: "\(song.id).jpg").path))
        #expect(stored.size.width * stored.scale == 1_080)
        let picture = try #require(await local.embeddedCover(of: song))
        #expect(picture.size.width * picture.scale == 1_600)
        for other in ["local-cover:edit-\(UUID().uuidString).jpg", "https://example.com/a.jpg"] {
            let edited = Song(
                platform: .local, id: song.id, title: song.title, artist: "", album: "", durationMs: 6_000, coverUrl: other, artists: [], albumId: nil,
                partId: 0, relativePath: song.relativePath, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
            )
            #expect(await local.embeddedCover(of: edited) == nil)
        }
    }

    /// 补全歌词和封面之前要先知道文件里已经有什么，写不进去的格式直接说不行
    @Test func embeddedPartsAreCounted() throws {
        for (name, format) in [("e.flac", kAudioFormatFLAC), ("e.m4a", kAudioFormatMPEG4AAC)] {
            let url = try make(name, format), copy = folder.appending(path: "copy-\(name)")
            #expect(try AudioTags.embedded(in: url) == .init())
            #expect(try AudioTags.write(fields, cover: cover, to: url))
            let found = try #require(try AudioTags.embedded(in: url))
            #expect(found.coverBytes >= cover.count / 2 && found.lyricBytes > 20)
            // 只有译文不算有歌词
            try FileManager.default.copyItem(at: url, to: copy)
            #expect(try AudioTags.write([.init(name: "TITLE", value: "晴天"), .init(name: "LYRICS", value: ""), .init(name: "LYRICS:TRANSLATION", value: "[00:01.00]flower")], cover: nil, to: copy))
            #expect(try AudioTags.embedded(in: copy)?.lyricBytes == 0)
        }
        let wave = try make("e.caf", kAudioFormatLinearPCM)
        #expect(try AudioTags.embedded(in: wave) == nil)
    }

    /// 逐字的原文、翻译和音译各存各的，读回来也要分开，安卓写的名字也认得
    @Test func ourOwnLyricsComeBackFromTheFile() async throws {
        let frame = Data([0xff, 0xfb, 0x90, 0x64]) + Data(count: 413), frames = (0..<200).reduce(into: Data()) { data, _ in data += frame }
        let words = "[1000,2000](1000,500,0)故事(1500,1500,0)的小黄花", mp3 = folder.appending(path: "words.mp3")
        try frames.write(to: mp3)
        let ours: [AudioTags.Field] = [.init(name: "LYRICS", value: "[00:01.00]故事的小黄花\n[00:01.00]flower"), .init(name: "NERI_LYRICS_ORIGINAL", value: words)]
        for (url, name) in [(mp3, "LYRICS:TRANSLATION"), (try make("words.flac", kAudioFormatFLAC), "LYRICS_TRANSLATED"), (try make("words.m4a", kAudioFormatMPEG4AAC), "NERI_LYRICS_TRANSLATED")] {
            #expect(try AudioTags.write(ours + [.init(name: name, value: "[00:01.00]flower"), .init(name: "NERI_LYRICS_ROMANIZED", value: "gu shi")], cover: cover, to: url))
            let found = try #require(await LocalScanner.lyrics(at: url))
            #expect(found.lyric == words && found.translation == "[00:01.00]flower" && found.romanization == "gu shi", "\(url.lastPathComponent)")
        }
        // 别的软件爱用 UTF-16
        func wide(_ text: String) -> Data { Data([0xff, 0xfe]) + text.data(using: .utf16LittleEndian)! }
        let body = Data([1]) + wide("LYRICS_TRANSLATED") + Data([0, 0]) + wide("一朵花"), other = folder.appending(path: "wide.mp3")
        let tag = Data("TXXX".utf8) + withUnsafeBytes(of: UInt32(body.count).bigEndian) { Data($0) } + Data([0, 0]) + body
        try (Data("ID3".utf8) + Data([3, 0, 0]) + Data([21, 14, 7, 0].map { UInt8(tag.count >> $0 & 0x7f) }) + tag + frames).write(to: other)
        #expect(try AudioTags.lyrics(in: other).translation == "一朵花")
        // 空行是歌词里的，只改译文时原文要原样写回去
        let spaced = "\n[00:01.00] 故事\n\n"
        #expect(try AudioTags.write([.init(name: "NERI_LYRICS_ORIGINAL", value: spaced)], cover: nil, to: mp3))
        #expect(try AudioTags.lyrics(in: mp3).original == spaced)
        #expect(try AudioTags.lyrics(in: make("none.caf", kAudioFormatLinearPCM)).original == nil)
    }

    @Test func releaseYearsComeInManyForms() {
        for (text, year) in ["2020": 2020, "2020-03-01": 2020, "01.03.2020": 2020, "℗ 1998 Sony": 1998, "": 0, "0000": 0, "12": 0, "20200301": 2020] {
            #expect(AlbumTags.releaseYear(text) == year, "\(text)")
        }
    }

    @Test func albumPositionsMatchTheSharedRule() {
        #expect(AlbumTags(track: 7).position == 1007 && AlbumTags(track: 3, disc: 2).position == 2003 && AlbumTags(disc: 2).position == 0)
    }

    /// 平台给的多半是文件头在前面的，声音数据的位置要跟着挪
    @Test func m4aWithHeaderFirst() async throws {
        let source = try make("source.m4a", kAudioFormatMPEG4AAC)
        let target = folder.appending(path: "b.m4a")
        let export = try #require(AVAssetExportSession(asset: AVURLAsset(url: source), presetName: AVAssetExportPresetPassthrough))
        export.shouldOptimizeForNetworkUse = true
        try await export.export(to: target, as: .m4a)
        let head = try Data(contentsOf: target)
        let moov = try #require(head.range(of: Data("moov".utf8))), mdat = try #require(head.range(of: Data("mdat".utf8)))
        #expect(moov.lowerBound < mdat.lowerBound)
        try await check(target)
    }

    /// 哔哩哔哩和 YouTube 给的是分片的
    @Test func fragmentedM4a() async throws {
        let url = folder.appending(path: "c.m4a")
        let writer = try AVAssetWriter(outputURL: url, fileType: .mp4)
        writer.movieFragmentInterval = CMTime(value: 1, timescale: 1)
        writer.initialMovieFragmentInterval = CMTime(value: 1, timescale: 1)
        writer.shouldOptimizeForNetworkUse = true
        let input = AVAssetWriterInput(mediaType: .audio, outputSettings: [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 44_100, AVNumberOfChannelsKey: 2])
        writer.add(input)
        #expect(writer.startWriting())
        writer.startSession(atSourceTime: .zero)
        let reader = try AVAssetReader(asset: AVURLAsset(url: make("tone.caf", kAudioFormatLinearPCM)))
        let track = try #require(try await reader.asset.loadTracks(withMediaType: .audio).first)
        let output = AVAssetReaderTrackOutput(track: track, outputSettings: [AVFormatIDKey: kAudioFormatLinearPCM])
        reader.add(output)
        reader.startReading()
        while let sample = output.copyNextSampleBuffer() {
            while !input.isReadyForMoreMediaData { try await Task.sleep(for: .milliseconds(5)) }
            input.append(sample)
        }
        input.markAsFinished()
        await writer.finishWriting()
        #expect(writer.status == .completed)
        #expect(try Data(contentsOf: url).range(of: Data("moof".utf8)) != nil)
        try await check(url)
    }

    /// ffmpeg 默认在每一段里写着绝对位置，末尾还有一张索引。文件头变长以后都要跟着挪
    @Test func fragmentsWithAbsolutePositions() async throws {
        let source = try #require(Bundle(for: Scratch.self).url(forResource: "fragments", withExtension: "m4a"))
        let url = folder.appending(path: "d.m4a")
        try FileManager.default.copyItem(at: source, to: url)
        try await check(url)
        let data = try Data(contentsOf: url)
        func number(_ at: Int, _ width: Int) -> Int { data[at..<at + width].reduce(0) { $0 << 8 | Int($1) } }
        var starts: [Int] = [], bases: [Int] = [], rest = 0
        while let found = data[rest...].range(of: Data("moof".utf8)) {
            starts.append(found.lowerBound - 4)
            rest = found.upperBound
            bases.append(number(try #require(data[rest...].range(of: Data("tfhd".utf8))).upperBound + 8, 8))
        }
        #expect(starts.count == 6)
        #expect(bases == starts)
        // 索引每一条：时间和位置各八个字节（或各四个），后面跟三个编号
        let table = try #require(data.range(of: Data("tfra".utf8))).upperBound
        let width = data[table] == 1 ? 8 : 4, step = width * 2 + 3 + [4, 2, 0].reduce(0) { $0 + number(table + 8, 4) >> $1 & 3 }
        #expect((0..<number(table + 12, 4)).map { number(table + 16 + $0 * step + width, width) } == starts)
    }

    /// 老文件里的标签不一定是 UTF-8，没提到的一个字节都不能变
    @Test func flacKeepsTextInOtherEncodings() throws {
        let url = try make("old.flac", kAudioFormatFLAC)
        let before = try samples(url)
        func little(_ value: Int) -> Data { withUnsafeBytes(of: UInt32(value).littleEndian) { Data($0) } }
        // “周杰伦”的 GBK 编码
        let artist = Data("ARTIST=".utf8) + Data([0xd6, 0xdc, 0xbd, 0xdc, 0xc2, 0xd7])
        func put(_ comments: Data) throws {
            var data = try Data(contentsOf: url)
            let block = Data([4]) + Data(little(comments.count).prefix(3).reversed()) + comments
            // 紧跟在 fLaC 和 34 字节的开头信息后面；系统写的那份去掉
            var parts = data.prefix(42) + block, at = 42
            while true {
                let type = data[at], length = data[at + 1..<at + 4].reduce(0) { $0 << 8 | Int($1) }
                if type & 0x7f != 4 { parts += data[at..<at + 4 + length] }
                at += 4 + length
                if type & 0x80 != 0 { break }
            }
            data = parts + Data([0x81, 0, 0, 0]) + data[at...]
            // 只有最后那个空白占位能带“最后一个”的记号
            var mark = 4
            while mark < parts.count { data[mark] &= 0x7f; mark += 4 + data[mark + 1..<mark + 4].reduce(0) { $0 << 8 | Int($1) } }
            try data.write(to: url)
        }
        try put(little(3) + Data("old".utf8) + little(1) + little(artist.count) + artist)
        #expect(try AudioTags.write([.init(name: "TITLE", value: "晴天")], cover: nil, to: url, keepsRest: true))
        let written = try Data(contentsOf: url)
        #expect(written.range(of: artist) != nil)
        #expect(written.range(of: Data("TITLE=晴天".utf8)) != nil)
        #expect(try samples(url) == before)

        // 标签写坏了的，用户自己的文件宁可不动
        try put(little(3) + Data("old".utf8) + little(5) + little(artist.count) + artist)
        let broken = try Data(contentsOf: url)
        #expect(try !AudioTags.write([.init(name: "TITLE", value: "晴天")], cover: nil, to: url, keepsRest: true))
        #expect(try Data(contentsOf: url) == broken)
    }

    @Test func mp3() async throws {
        // 128 kbps 的静音帧，加上平台常带的旧标签：曲目号要留着，旧歌名换掉
        let frame = Data([0xff, 0xfb, 0x90, 0x64]) + Data(count: 413)
        func old(_ name: String, _ text: String) -> Data {
            let body = Data([0]) + Data(text.utf8)
            return Data(name.utf8) + withUnsafeBytes(of: UInt32(body.count).bigEndian) { Data($0) } + Data([0, 0]) + body
        }
        let tags = old("TRCK", "7/11") + old("TIT2", "Old title")
        let url = folder.appending(path: "a.mp3")
        let header = Data("ID3".utf8) + Data([3, 0, 0, 0, 0, 0, UInt8(tags.count)])
        try (header + tags + (0..<200).reduce(into: Data()) { data, _ in data += frame }).write(to: url)
        try await check(url)
        let written = try Data(contentsOf: url)
        #expect(written.range(of: Data("7/11".utf8)) != nil)
        #expect(written.range(of: Data("Old title".utf8)) == nil)
    }

    /// 用户自己的文件：没改的标签一项都不能丢，空的那一项是去掉
    @Test func editingKeepsEverythingElse() async throws {
        let frame = Data([0xff, 0xfb, 0x90, 0x64]) + Data(count: 413)
        func old(_ name: String, _ body: Data) -> Data {
            Data(name.utf8) + withUnsafeBytes(of: UInt32(body.count).bigEndian) { Data($0) } + Data([0, 0]) + body
        }
        func text(_ value: String) -> Data { Data([0]) + Data(value.utf8) }
        let tags = old("TIT2", text("Old title")) + old("TALB", text("Kept album")) + old("TYER", text("2003")) + old("APIC", text("image/jpeg") + Data([0, 3, 0]) + cover)
            + old("TXXX", text("REPLAYGAIN") + Data([0]) + Data("-7.1".utf8)) + old("USLT", Data([0]) + Data("eng".utf8) + Data([0]) + Data("old words".utf8))
        let size = tags.count
        let header = Data("ID3".utf8) + Data([3, 0, 0]) + Data([21, 14, 7, 0].map { UInt8(size >> $0 & 0x7f) })
        let mp3 = folder.appending(path: "own.mp3")
        try (header + tags + (0..<200).reduce(into: Data()) { data, _ in data += frame }).write(to: mp3)
        let flac = try make("own.flac", kAudioFormatFLAC), m4a = try make("own.m4a", kAudioFormatMPEG4AAC)
        for url in [flac, m4a] { #expect(try AudioTags.write(fields, cover: cover, to: url)) }

        for url in [mp3, flac, m4a] {
            let before = try samples(url)
            #expect(try AudioTags.write([.init(name: "TITLE", value: "新歌名")], cover: nil, to: url, keepsRest: true))
            #expect(try samples(url) == before)
            let metadata = try await AVURLAsset(url: url).load(.metadata)
            func value(_ key: AVMetadataKey) async throws -> String? {
                for item in metadata where item.commonKey == key { return try await item.load(.stringValue) }
                return nil
            }
            #expect(try await value(.commonKeyTitle) == "新歌名")
            #expect(try await value(.commonKeyAlbumName) == (url == mp3 ? "Kept album" : "叶惠美"))
            #expect(try Data(contentsOf: url).range(of: cover) != nil, "封面丢了：\(url.lastPathComponent)")
            #expect(await LocalScanner.lyrics(at: url)?.lyric.isEmpty == false)
            #expect(try AudioTags.write([.init(name: "LYRICS", value: "")], cover: nil, to: url, keepsRest: true))
            #expect(await LocalScanner.lyrics(at: url) == nil)
        }
        let written = try Data(contentsOf: mp3)
        for kept in ["-7.1", "2003", "REPLAYGAIN"] { #expect(written.range(of: Data(kept.utf8)) != nil, "丢了 \(kept)") }
        #expect(written.range(of: Data("Old title".utf8)) == nil && written.range(of: Data("old words".utf8)) == nil)

        // 读不明白的老格式不动它
        let ancient = folder.appending(path: "ancient.mp3"), content = Data("ID3".utf8) + Data([2, 0, 0, 0, 0, 0, 20]) + Data(count: 20) + frame
        try content.write(to: ancient)
        #expect(try !AudioTags.write([.init(name: "TITLE", value: "新歌名")], cover: nil, to: ancient, keepsRest: true))
        #expect(try Data(contentsOf: ancient) == content)
    }

    /// 安卓写的翻译和原文是同一种标签，靠名字区分。只换原文时翻译要留着
    @Test func changingTheLyricsKeepsTheTranslation() async throws {
        let frame = Data([0xff, 0xfb, 0x90, 0x64]) + Data(count: 413)
        func words(_ name: String, _ text: String) -> Data {
            let body = Data([3]) + Data("eng".utf8) + Data(name.utf8) + Data([0]) + Data(text.utf8)
            return Data("USLT".utf8) + withUnsafeBytes(of: UInt32(body.count).bigEndian) { Data($0) } + Data([0, 0]) + body
        }
        let tags = words("", "old words") + words("TRANSLATION", "kept translation")
        let url = folder.appending(path: "translated.mp3")
        try (Data("ID3".utf8) + Data([3, 0, 0]) + Data([21, 14, 7, 0].map { UInt8(tags.count >> $0 & 0x7f) }) + tags + (0..<20).reduce(into: Data()) { data, _ in data += frame })
            .write(to: url)
        #expect(try AudioTags.write([.init(name: "LYRICS", value: "new words")], cover: nil, to: url, keepsRest: true))
        let written = try Data(contentsOf: url)
        #expect(written.range(of: Data("kept translation".utf8)) != nil && written.range(of: Data("old words".utf8)) == nil)
        #expect(try AudioTags.write([.init(name: "LYRICS:TRANSLATION", value: "")], cover: nil, to: url, keepsRest: true))
        #expect(try Data(contentsOf: url).range(of: Data("kept translation".utf8)) == nil)
    }

    /// 改名字之前先看文件里写着什么，没变的不写
    @Test func labelsComeFromTheFile() async throws {
        let url = try make("labels.m4a", kAudioFormatMPEG4AAC)
        #expect(try AudioTags.write(fields, cover: nil, to: url))
        let labels = await LocalScanner.labels(at: url)
        #expect(labels.title == fields.first { $0.name == "TITLE" }?.value && labels.artist == fields.first { $0.name == "ARTIST" }?.value)
    }

    /// 旧的 iTunes 写 2.4 版时长度还按老写法。读错长度会跳到别处，正好遇上 0 就像是标签完了，后面的全丢
    @Test func oldITunesSizesAreUnderstood() throws {
        func put(_ name: String, _ body: Data) -> Data {
            Data(name.utf8) + withUnsafeBytes(of: UInt32(body.count).bigEndian) { Data($0) } + Data([0, 0]) + body
        }
        func text(_ value: String) -> Data { Data([0]) + Data(value.utf8) }
        let frame = Data([0xff, 0xfb, 0x90, 0x64]) + Data(count: 413), back = Data([0xff, 0xd8, 0xff, 0xe0]) + Data(repeating: 9, count: 300)
        func file(_ tags: Data) -> Data { Data("ID3".utf8) + Data([4, 0, 0]) + Data([21, 14, 7, 0].map { UInt8(tags.count >> $0 & 0x7f) }) + tags + frame + frame }
        let tags = put("TIT2", text("Old title")) + put("COMM", Data([1]) + Data("eng".utf8) + Data(count: 296)) + put("TALB", text("Kept album"))
            + put("APIC", text("image/jpeg") + Data([0, 4, 0]) + back) + put("APIC", text("image/jpeg") + Data([0, 3, 0]) + Data([0xff, 0xd8, 0xff]) + Data("old front".utf8))
        let url = folder.appending(path: "itunes.mp3")
        try file(tags + Data(count: 64)).write(to: url)
        #expect(try AudioTags.write([.init(name: "TITLE", value: "新歌名")], cover: cover, to: url, keepsRest: true))
        let written = try Data(contentsOf: url)
        for kept in [Data("Kept album".utf8), Data("COMM".utf8), back, cover] { #expect(written.range(of: kept) != nil) }
        for gone in ["Old title", "old front"] { #expect(written.range(of: Data(gone.utf8)) == nil) }

        // 后面跟着读不懂的内容，宁可不写
        let odd = file(tags + Data(count: 16) + Data("rest".utf8))
        try odd.write(to: url)
        #expect(try !AudioTags.write([.init(name: "TITLE", value: "新歌名")], cover: nil, to: url, keepsRest: true))
        #expect(try Data(contentsOf: url) == odd)
    }

    /// 换的是正面封面，封底和内页图还在
    @Test func flacKeepsTheOtherPictures() throws {
        let url = try make("booklet.flac", kAudioFormatFLAC)
        let before = try samples(url), old = Data([0xff, 0xd8, 0xff]) + Data("old front".utf8), back = Data([0xff, 0xd8, 0xff]) + Data("back side".utf8)
        func block(_ kind: UInt8, _ picture: Data) -> Data {
            func big(_ value: Int) -> Data { withUnsafeBytes(of: UInt32(value).bigEndian) { Data($0) } }
            let body = Data([0, 0, 0, kind]) + big(10) + Data("image/jpeg".utf8) + Data(count: 20) + big(picture.count) + picture
            return Data([6]) + big(body.count).dropFirst() + body
        }
        var data = try Data(contentsOf: url)
        data.insert(contentsOf: block(4, back) + block(3, old), at: 42)
        try data.write(to: url)
        #expect(FlacPicture.read(from: url) == old)
        #expect(try AudioTags.write([], cover: cover, to: url, keepsRest: true))
        #expect(FlacPicture.read(from: url) == cover)
        let written = try Data(contentsOf: url)
        #expect(written.range(of: back) != nil && written.range(of: old) == nil)
        #expect(try samples(url) == before)
    }

    /// 写到一半被系统结束时留下的副本，下次打开时清掉；正在写的和别人的隐藏文件不动
    @Test func leftoversAreRemoved() throws {
        let inner = folder.appending(path: "Music")
        try FileManager.default.createDirectory(at: inner, withIntermediateDirectories: true)
        let stale = inner.appending(path: ".\(UUID().uuidString).tmp"), fresh = inner.appending(path: ".\(UUID().uuidString).tmp"), other = inner.appending(path: ".notes.tmp")
        for url in [stale, fresh, other] { try Data([1]).write(to: url) }
        for url in [stale, other] { try FileManager.default.setAttributes([.creationDate: Date.now.addingTimeInterval(-3600)], ofItemAtPath: url.path) }
        AudioTags.removeLeftovers(under: folder)
        #expect([stale, fresh, other].map { FileManager.default.fileExists(atPath: $0.path) } == [false, true, true])
    }

    /// 准备标签的工夫，这个位置上换成了另一首歌：不能把它盖掉，也不留下副本
    @Test func aFileThatWasReplacedMeanwhileIsLeftAlone() throws {
        let url = try make("replaced.flac", kAudioFormatFLAC), other = Data("another song".utf8), inside = url.deletingLastPathComponent()
        let before = try FileManager.default.contentsOfDirectory(atPath: inside.path).sorted()
        #expect(throws: AudioTags.Problem.replaced) {
            try AudioTags.write(fields, cover: nil, to: url, isSame: {
                try? other.write(to: url)
                return false
            })
        }
        #expect(try Data(contentsOf: url) == other)
        #expect(try FileManager.default.contentsOfDirectory(atPath: inside.path).sorted() == before)
    }

    @Test func leavesOtherFilesAlone() throws {
        let url = folder.appending(path: "a.webm")
        let content = Data([0x1a, 0x45, 0xdf, 0xa3]) + Data(repeating: 7, count: 500)
        try content.write(to: url)
        #expect(try !AudioTags.write(fields, cover: nil, to: url))
        #expect(try Data(contentsOf: url) == content)
        try Data("fLaC".utf8).write(to: url)
        #expect(throws: (any Error).self) { try AudioTags.write(fields, cover: nil, to: url) }
        #expect(try Data(contentsOf: url) == Data("fLaC".utf8))
    }
}
