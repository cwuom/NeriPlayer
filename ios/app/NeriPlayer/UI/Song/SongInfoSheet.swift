import AVFoundation
import NeriCore
import SwiftUI
import UniformTypeIdentifiers

/// 歌曲信息：点一行就复制；下面是听歌记录和本机文件
struct SongInfoSheet: View {
    let song: Song
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var record: SongRecord?
    @State private var file: SongFile?
    @State private var cover: PictureRequest?
    @State private var insight: SongInsight?

    var body: some View {
        NavigationStack {
            List {
                Section {
                    HStack(spacing: 16) {
                        Button { if let reference = song.coverUrl { cover = PictureRequest(references: [reference]) } } label: {
                            CoverImage(reference: song.coverUrl, size: 84, cornerRadius: 12)
                        }
                        .buttonStyle(.pressable(0.95))
                        .disabled(song.coverUrl == nil)
                        .accessibilityLabel("查看大图")
                        VStack(alignment: .leading, spacing: 4) {
                            Text(song.title).font(.title3.weight(.semibold)).lineLimit(2)
                            Text(verbatim: app.mods.origin(of: song)).font(.subheadline).foregroundStyle(.secondary)
                        }
                    }
                    .listRowBackground(Color.clear)
                    // 系统按分组的圆角裁每一行，封面贴着边会被切掉角
                    .listRowInsets(.init(top: 8, leading: 16, bottom: 8, trailing: 16))
                }
                if let record { Section("听歌记录") { SongRecordView(record: record).listRowBackground(Color.clear).listRowInsets(.init()) } }
                Section {
                    row("歌名", song.title)
                    row("歌手名", song.artist)
                    row("所属专辑", song.album)
                    if song.durationMs > 0 { row("时长", clock(song.durationMs)) }
                    if song.isRemote { row("编号", song.id) }
                } footer: { Text("点一下就能复制") }
                if let insight, !insight.moods.isEmpty || insight.bpm > 0 || !insight.chorus.isEmpty {
                    Section("情绪和高潮") {
                        let moods = insight.moods.compactMap { item in Mood(rawValue: item.mood).map { "\(String(localized: $0.title)) \(item.weight.formatted(.percent.precision(.fractionLength(0))))" } }
                        row("情绪", moods.joined(separator: "、"))
                        row("风格", insight.tags.joined(separator: "、"))
                        if insight.bpm > 0 { row("每分钟拍数", "\(insight.bpm)") }
                        if let chorus = insight.chorus.first, !insight.isChorusTentative { row("高潮", "\(clock(chorus.startMs))–\(clock(chorus.endMs))") }
                    }
                }
                if let tags = file?.tags, !tags.isEmpty {
                    Section("文件里的标签") {
                        row("专辑艺术家", tags.albumArtist)
                        row("作曲", tags.composer)
                        row("流派", tags.genre)
                        if tags.year > 0 { row("年份", String(tags.year)) }
                        if tags.track > 0 { row("曲目号", String(tags.track)) }
                        if tags.disc > 0 { row("碟号", String(tags.disc)) }
                    }
                }
                if let file {
                    Section("本机文件") {
                        row("文件名", file.name)
                        row("大小", file.size)
                        if let folder = file.folder { row("所在文件夹", folder) }
                        if let audio = file.audio {
                            row("编码", audio.codec)
                            if audio.sampleRate > 0 { row("采样率", "\((audio.sampleRate / 1000).formatted(.number.precision(.fractionLength(0...1)))) kHz") }
                            if audio.bits > 0 { row("位深", "\(audio.bits) bit") }
                            if audio.channels > 0 { row("声道", audio.channels == 1 ? String(localized: "单声道") : audio.channels == 2 ? String(localized: "立体声") : String(audio.channels)) }
                        }
                        if file.kbps > 0 { row("码率", "\(file.kbps) kbps") }
                        row("文件类型", file.mime)
                        if file.hasCover { row("封面来源", String(localized: "文件内嵌")) }
                        if let source = file.lyrics { row("歌词来源", source) }
                        ShareLink(item: file.url) { Label("分享文件", systemImage: "square.and.arrow.up") }
                    }
                }
                Section {
                    Button("复制全部信息", systemImage: "doc.on.doc") { copyText(summary, app: app) }
                }
            }
            .navigationTitle("歌曲信息")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } } }
        }
        .fullScreenCover(item: $cover) { PictureViewer(request: $0) }
        // 开着的时候这首歌分析好了，跟着补上
        .onChange(of: app.player.insight) { _, value in if app.player.isCurrent(song), let value { insight = value } }
        .task {
            record = try? await app.core.details.record(song: song)
            insight = try? await app.core.insights.stored(song: song, durationMs: song.durationMs)
            if let url = await app.downloads.file(of: song) { file = await SongFile.read(url, isLocal: !song.isRemote) }
        }
        .presentationDetents([.medium, .large])
    }

    @ViewBuilder
    private func row(_ title: LocalizedStringKey, _ value: String) -> some View {
        if !value.isEmpty {
            Button { copyText(value, app: app) } label: {
                LabeledContent(title) { Text(value).multilineTextAlignment(.trailing).lineLimit(3) }.contentShape(.rect)
            }
            .buttonStyle(.plain)
        }
    }

    private var summary: String {
        [song.title, song.artist, song.album, song.shareURL?.absoluteString].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: "\n")
    }
}

nonisolated private struct SongFile: Sendable {
    let url: URL
    let name: String
    let size: String
    let folder: String?
    let mime: String
    let kbps: Int
    let audio: AudioDetails?
    let tags: AlbumTags
    let hasCover: Bool
    /// 歌词是文件旁边的 .lrc 还是写在文件里的，没有时为空
    let lyrics: String?

    @concurrent
    static func read(_ url: URL, isLocal: Bool) async -> SongFile {
        let bytes = Int64((try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0)
        let asset = AVURLAsset(url: url)
        let seconds = (try? await asset.load(.duration).seconds) ?? 0
        let metadata = (try? await asset.load(.metadata)) ?? []
        let folder = url.deletingLastPathComponent().path.replacingOccurrences(of: URL.documentsDirectory.path, with: "").trimmingCharacters(in: ["/"])
        let hasSidecar = FileManager.default.fileExists(atPath: url.deletingPathExtension().appendingPathExtension("lrc").path)
        let hasEmbedded = if hasSidecar { false } else { await LocalScanner.lyrics(at: url) != nil }
        return SongFile(
            url: url, name: url.lastPathComponent, size: bytes.formatted(.byteCount(style: .file)), folder: isLocal && !folder.isEmpty ? folder : nil,
            mime: UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? "", kbps: seconds > 0 && seconds.isFinite ? Int(Double(bytes) * 8 / seconds / 1000) : 0,
            audio: await AudioDetails.read(asset), tags: await AlbumTags.read(from: metadata), hasCover: await LocalScanner.artwork(at: url) != nil,
            lyrics: hasSidecar ? String(localized: "同名 .lrc 文件") : hasEmbedded ? String(localized: "文件内嵌") : nil
        )
    }
}
