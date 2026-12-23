import NeriCore
import SwiftUI

/// 补全列表里的一首歌。显示的就是存进去以后的样子，点开可以逐样核对、换一首或换一份歌词
struct CompletionSongRow: View {
    let model: CompletionModel
    let row: CompletionRow
    let stage: SyncSongCompletionStage
    let isOpen: Bool
    let toggle: () -> Void

    private var isReview: Bool { stage == .review }
    private var canOpen: Bool { isReview && row.isReviewable }
    private var canPick: Bool { isReview && row.phase == .ready }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 12) {
                if canPick { CurationCheck(title: "保存这首歌", isOn: row.hasSelection) { model.select(row, !row.hasSelection) }.transition(.move(edge: .leading).combined(with: .opacity)) }
                Button(action: toggle) {
                    HStack(spacing: 12) {
                        CoverImage(reference: uses(.cover) ? row.newCoverUrl : row.coverUrl, size: 48, cornerRadius: 7)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(verbatim: (uses(.names) ? row.newTitle : nil) ?? row.title).lineLimit(1)
                            Text(verbatim: (uses(.names) ? row.newArtist : nil) ?? row.artist).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                            if uses(.names), row.newTitle != nil, row.newTitle != row.title { Text("原标题：\(row.title)").font(.caption).foregroundStyle(.tertiary).lineLimit(1) }
                            summary
                        }
                        .contentTransition(.opacity)
                        Spacer(minLength: 0)
                        if canOpen {
                            Image(systemName: "chevron.down").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary).rotationEffect(.degrees(isOpen ? 180 : 0))
                        } else if !isReview { CompletionPhaseIcon(phase: row.phase) }
                    }
                    .contentShape(.rect)
                }
                // 用 disabled 会整行变灰，正在找的时候看着像出了错
                .allowsHitTesting(canOpen)
                .accessibilityRemoveTraits(canOpen ? [] : .isButton)
                .accessibilityValue(isOpen ? "已展开" : "")
            }
            if isOpen { CompletionDetail(model: model, row: row).padding(.leading, canPick ? 38 : 0).transition(.opacity) }
        }
        .buttonStyle(.plain)
        .opacity(isReview && !row.isReviewable ? 0.6 : 1)
    }

    /// 找的时候给看找到了什么，核对和保存时只算勾上的
    private func uses(_ part: SyncSongCompletionPart) -> Bool { stage == .analyzing ? row.phase == .ready && row.offers(part: part) : row.saves(part: part) }

    @ViewBuilder
    private var summary: some View {
        if row.phase == .ready {
            HStack(spacing: 5) {
                ForEach([SyncSongCompletionPart.names, .cover, .lyrics], id: \.name) { part in
                    if row.offers(part: part) { chip(part.shortTitle, isOn: uses(part)) }
                }
                if row.offers(part: .lyrics), lyric?.hasWordTiming == true { Badge(String(localized: "逐字")) }
                if row.confidence != "HIGH" { CurationTrust(level: row.confidence) }
            }
            .lineLimit(1)
            .padding(.top, 1)
        } else {
            Text(phaseText).font(.caption).foregroundStyle(row.phase == .failed ? AnyShapeStyle(.red) : AnyShapeStyle(.secondary)).lineLimit(1)
        }
    }

    private var lyric: FoundLyric? { row.lyrics.indices.contains(Int(row.lyricIndex)) ? row.lyrics[Int(row.lyricIndex)] : nil }

    private func chip(_ text: LocalizedStringKey, isOn: Bool) -> some View {
        Text(text).font(.caption2.weight(.medium))
            .foregroundStyle(isOn ? AnyShapeStyle(.tint) : AnyShapeStyle(.tertiary))
            .strikethrough(!isOn)
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .background(isOn ? AnyShapeStyle(.tint.opacity(0.13)) : AnyShapeStyle(.fill.quaternary), in: .capsule)
    }

    private var phaseText: LocalizedStringKey {
        switch row.phase {
        case .queued: "等待匹配"
        case .complete: "信息已经完整"
        case .noMatch: canOpen ? "没有能补的，点开可以换一首再找" : "没有找到可信的结果"
        case .saving: "正在保存"
        case .saved: "已保存"
        case .failed: "保存失败"
        default: "正在搜索"
        }
    }
}

private struct CompletionPhaseIcon: View {
    let phase: SyncSongCompletionPhase

    var body: some View {
        Group {
            switch phase {
            case .searching, .waiting, .listening, .saving: ProgressView().controlSize(.small)
            case .ready, .saved: Image(systemName: "checkmark.circle.fill").foregroundStyle(.tint)
            case .complete: Image(systemName: "checkmark").foregroundStyle(.tertiary)
            case .noMatch: Image(systemName: "minus").foregroundStyle(.tertiary)
            case .failed: Image(systemName: "exclamationmark.circle.fill").foregroundStyle(.red)
            default: Color.clear
            }
        }
        .frame(width: 24, height: 24)
        .transition(.opacity)
        // 旁边的小字已经说了
        .accessibilityHidden(true)
    }
}

/// 展开以后：每一样换不换、换成什么样，以及别的候选
private struct CompletionDetail: View {
    let model: CompletionModel
    let row: CompletionRow

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            if row.offers(part: .names), let title = row.newTitle {
                toggle(.names) { Text(verbatim: [title, row.newArtist ?? ""].filter { !$0.isEmpty }.joined(separator: " - ")).font(.footnote).foregroundStyle(.secondary) }
            }
            if row.offers(part: .cover), let cover = row.newCoverUrl {
                VStack(alignment: .leading, spacing: 10) {
                    toggle(.cover) {}
                    HStack(spacing: 14) {
                        shown(row.coverUrl, "现在")
                        Image(systemName: "arrow.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary).accessibilityHidden(true)
                        shown(cover, "换成")
                    }
                }
            }
            lyrics
            if row.tracks.count > 1 { tracks }
            if row.lyrics.count > 1, row.wants(part: .lyrics) { otherLyrics }
        }
        .padding(.bottom, 6)
    }

    private func toggle(_ part: SyncSongCompletionPart, @ViewBuilder note: () -> some View) -> some View {
        Toggle(isOn: .init(get: { row.saves(part: part) }, set: { model.select(row, part, $0) })) {
            VStack(alignment: .leading, spacing: 3) {
                Text(part.title)
                note()
            }
        }
    }

    private func shown(_ cover: String?, _ title: LocalizedStringKey) -> some View {
        VStack(spacing: 5) {
            CoverImage(reference: cover, size: 72, cornerRadius: 10)
            Text(title).font(.caption).foregroundStyle(.secondary)
        }
        .accessibilityElement(children: .combine)
    }

    @ViewBuilder
    private var lyrics: some View {
        if row.isRefreshing {
            HStack(spacing: 10) {
                ProgressView().controlSize(.small)
                Text("正在找这首歌的歌词").font(.footnote).foregroundStyle(.secondary)
            }
        } else if row.offers(part: .lyrics), row.lyrics.indices.contains(Int(row.lyricIndex)) {
            let lyric = row.lyrics[Int(row.lyricIndex)]
            VStack(alignment: .leading, spacing: 8) {
                toggle(.lyrics) {
                    HStack(spacing: 6) {
                        Text(lyric.source.displayName).font(.footnote).foregroundStyle(.secondary)
                        if lyric.hasWordTiming { Badge(String(localized: "逐字")) }
                        if lyric.hasTranslation { Badge(String(localized: "翻译")) }
                    }
                }
                if lyric.isShifted { Text("歌词按另一个版本的时长找到，时间可能要校准").font(.footnote).foregroundStyle(.orange) }
                LyricPreview(lines: lyric.preview(lines: 4))
            }
        }
    }

    private var tracks: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("找到的歌曲").font(.subheadline.weight(.semibold))
            VStack(spacing: 0) {
                ForEach(Array(row.tracks.enumerated()), id: \.offset) { index, track in
                    choice(isOn: index == row.trackIndex) { model.chooseTrack(index, for: row) } content: {
                        CoverImage(reference: track.coverUrl, size: 36, cornerRadius: 6)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(verbatim: track.title).font(.subheadline).lineLimit(1)
                            Text(verbatim: track.artist).font(.footnote).foregroundStyle(.secondary).lineLimit(1)
                        }
                        Spacer(minLength: 0)
                        if track.confidence != "HIGH" { CurationTrust(level: track.confidence) }
                    }
                }
            }
            .background(.fill.quaternary, in: .rect(cornerRadius: 14, style: .continuous))
        }
    }

    private var otherLyrics: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("找到的歌词").font(.subheadline.weight(.semibold))
            VStack(spacing: 0) {
                ForEach(Array(row.lyrics.enumerated()), id: \.offset) { index, lyric in
                    choice(isOn: index == row.lyricIndex) { model.chooseLyric(index, for: row) } content: {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(verbatim: "\(lyric.title) - \(lyric.artist)").font(.subheadline).lineLimit(1)
                            HStack(spacing: 6) {
                                Text(lyric.source.displayName).font(.footnote).foregroundStyle(.secondary)
                                if lyric.hasWordTiming { Badge(String(localized: "逐字")) }
                            }
                        }
                        Spacer(minLength: 0)
                        if lyric.confidence != "HIGH" { CurationTrust(level: lyric.confidence) }
                    }
                }
            }
            .background(.fill.quaternary, in: .rect(cornerRadius: 14, style: .continuous))
        }
    }

    private func choice(isOn: Bool, action: @escaping () -> Void, @ViewBuilder content: () -> some View) -> some View {
        Button { if !isOn { action() } } label: {
            HStack(spacing: 10) {
                content()
                Image(systemName: isOn ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(isOn ? AnyShapeStyle(.tint) : AnyShapeStyle(.quaternary))
                    .contentTransition(.symbolEffect(.replace))
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .frame(minHeight: 44)
            .contentShape(.rect)
        }
        .haptic(.selection, trigger: isOn) { _, new in new }
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }
}

extension SyncSongCompletionPart {
    /// 列表里地方小，只写最短的
    fileprivate var shortTitle: LocalizedStringKey { self == .names ? "歌名" : title }
}
