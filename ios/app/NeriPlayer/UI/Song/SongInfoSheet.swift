import AVFoundation
import NeriCore
import SwiftUI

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
                            Text(song.platform.displayName).font(.subheadline).foregroundStyle(.secondary)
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
                if let file {
                    Section("本机文件") {
                        row("文件名", file.name)
                        row("格式", file.format)
                        row("大小", file.size)
                        if let folder = file.folder { row("所在文件夹", folder) }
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
    let format: String
    let size: String
    let folder: String?

    /// 格式里带上采样率和码率，和平台标的音质对得上
    @concurrent
    static func read(_ url: URL, isLocal: Bool) async -> SongFile {
        let bytes = Int64((try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0)
        var parts = [url.pathExtension.uppercased()]
        if let audio = try? AVAudioFile(forReading: url) {
            let rate = audio.fileFormat.sampleRate, seconds = Double(audio.length) / max(1, rate)
            parts.append("\((rate / 1000).formatted(.number.precision(.fractionLength(0...1)))) kHz")
            if seconds > 0, bytes > 0 { parts.append("\(Int(Double(bytes) * 8 / seconds / 1000)) kbps") }
        }
        let folder = url.deletingLastPathComponent().path.replacingOccurrences(of: URL.documentsDirectory.path, with: "").trimmingCharacters(in: ["/"])
        return SongFile(
            url: url, name: url.lastPathComponent, format: parts.filter { !$0.isEmpty }.joined(separator: " · "),
            size: bytes.formatted(.byteCount(style: .file)), folder: isLocal && !folder.isEmpty ? folder : nil
        )
    }
}
