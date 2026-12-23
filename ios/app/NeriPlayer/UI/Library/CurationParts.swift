import NeriCore
import SwiftUI

// 补全歌曲信息和补全歌词封面是两件事，长得要像一件事，共用的零件都在这里

/// 列表右上角的入口。在后台跑的时候显示进度，找完了等着核对时带一个小圆点，随时点回来看
struct CurationButton: View {
    let title: LocalizedStringKey
    /// 正在跑的那一批做到哪了，没有在跑时为空
    let progress: Double?
    let awaitsReview: Bool
    let open: () -> Void

    var body: some View {
        Button(action: open) {
            if let progress {
                ProgressView(value: progress).progressViewStyle(RingProgress())
            } else {
                Image(systemName: "wand.and.sparkles").symbolRenderingMode(.monochrome)
                    .overlay(alignment: .topTrailing) {
                        if awaitsReview { Circle().fill(.tint).frame(width: 7, height: 7).offset(x: 4, y: -3).transition(.scale) }
                    }
            }
        }
        .animation(Motion.snappy, value: awaitsReview)
        .accessibilityLabel(title)
        .accessibilityValue(awaitsReview ? "找好了，等你核对" : "")
    }
}

private struct RingProgress: ProgressViewStyle {
    func makeBody(configuration: Configuration) -> some View {
        ZStack {
            Circle().stroke(.quaternary, lineWidth: 2.5)
            Circle().trim(from: 0, to: max(0.04, configuration.fractionCompleted ?? 0)).stroke(.tint, style: .init(lineWidth: 2.5, lineCap: .round)).rotationEffect(.degrees(-90))
        }
        .frame(width: 20, height: 20)
        .animation(Motion.gentle, value: configuration.fractionCompleted)
    }
}

/// 面板底部放按钮的一条
struct CurationBar<Content: View>: View {
    /// 按钮上面的一句说明
    var note: LocalizedStringKey?
    @ViewBuilder let content: Content

    var body: some View {
        VStack(spacing: 10) {
            if let note { Text(note).font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center) }
            HStack(spacing: 12) { content }.buttonBorderShape(.capsule)
        }
        .frame(maxWidth: 520)
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
        .frame(maxWidth: .infinity)
        .background(.bar)
    }
}

extension View {
    func curationLabel() -> some View { fontWeight(.semibold).lineLimit(1).minimumScaleFactor(0.8).frame(maxWidth: .infinity, minHeight: 32) }
}

/// 分类的一排按钮，每个后面写着有多少首
struct CurationFilters<Kind: Equatable>: View {
    let kinds: [(kind: Kind, name: LocalizedStringKey, count: Int)]
    let selected: Kind
    let select: (Kind) -> Void

    var body: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                ForEach(Array(kinds.enumerated()), id: \.offset) { _, item in
                    Chip(title: Text(item.name) + Text(verbatim: " \(item.count)"), isSelected: selected == item.kind) { withAnimation(Motion.snappy) { select(item.kind) } }
                }
            }
            .padding(.horizontal, 16)
        }
        .scrollIndicators(.hidden)
        .listRowInsets(.init(top: 4, leading: 0, bottom: 8, trailing: 0))
    }
}

/// 展开和收起不常用的选项
struct MoreOptionsRow: View {
    @Binding var isOpen: Bool

    var body: some View {
        Button { withAnimation(Motion.gentle) { isOpen.toggle() } } label: {
            HStack {
                Text("更多选项")
                Spacer()
                Image(systemName: "chevron.down").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary).rotationEffect(.degrees(isOpen ? 180 : 0))
            }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityValue(isOpen ? "已展开" : "已收起")
    }
}

/// 每首歌前面的勾
struct CurationCheck: View {
    let title: LocalizedStringKey
    let isOn: Bool
    let toggle: () -> Void

    var body: some View {
        Button(action: toggle) {
            Image(systemName: isOn ? "checkmark.circle.fill" : "circle").font(.title3)
                .foregroundStyle(isOn ? AnyShapeStyle(.tint) : AnyShapeStyle(.tertiary)).contentTransition(.symbolEffect(.replace))
                .frame(minWidth: 26, minHeight: 44)
                .contentShape(.rect)
        }
        .accessibilityLabel(title)
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }
}

/// 找到的歌词的前几行
struct LyricPreview: View {
    let lines: [String]

    var body: some View {
        Text(verbatim: lines.joined(separator: "\n"))
            .font(.footnote)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(12)
            .background(.fill.quaternary, in: .rect(cornerRadius: 12, style: .continuous))
    }
}

/// 找到的结果有多大把握是同一首歌
struct CurationTrust: View {
    let level: String

    var body: some View {
        let (text, color): (LocalizedStringKey, Color) = switch level {
        case "HIGH": ("很可靠", .green)
        case "MEDIUM": ("比较可靠", .orange)
        default: ("不太确定，请核对", .red)
        }
        Text(text).font(.caption2.weight(.semibold)).foregroundStyle(color).padding(.horizontal, 6).padding(.vertical, 2).background(color.opacity(0.14), in: .capsule)
    }
}
