import NeriCore
import SwiftUI

/// 载入中的灰色占位行，外形和真实内容一致，出现时不会跳
struct SkeletonRows: View {
    var count = 8

    var body: some View {
        ForEach(0..<count, id: \.self) { _ in
            HStack(spacing: 12) {
                RoundedRectangle(cornerRadius: 7).fill(.fill.tertiary).frame(width: 48, height: 48)
                VStack(alignment: .leading, spacing: 8) {
                    Capsule().fill(.fill.tertiary).frame(width: 170, height: 12)
                    Capsule().fill(.fill.quaternary).frame(width: 110, height: 10)
                }
                Spacer()
            }
            .listRowSeparator(.hidden)
        }
        .modifier(Breathing())
        .accessibilityHidden(true)
    }
}

struct Breathing: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func body(content: Content) -> some View {
        if reduceMotion {
            content
        } else {
            content.phaseAnimator([1, 0.45]) { view, opacity in view.opacity(opacity) } animation: { _ in .easeInOut(duration: 0.9) }
        }
    }
}

/// 整页的失败提示，永远给一个能点的出路
struct FailureView: View {
    let kind: ErrorKind
    /// 模组的哪个来源没取到。分类只说得出是模组的问题，原因要问它
    var source: String?
    let retry: () -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        ContentUnavailableView {
            Label(String(localized: reason ?? kind.text), systemImage: kind.symbol)
        } actions: {
            Button("重试", action: retry).buttonStyle(.bordered).buttonBorderShape(.capsule)
        }
    }

    private var reason: LocalizedStringResource? {
        guard kind == .mod, let source, let trouble = app.core.mods.sources.trouble(sourceId: source) else { return nil }
        return trouble.known ?? "模组没能取到内容：\(trouble.detail)"
    }
}

struct ToastView: View {
    let toast: Toast

    var body: some View {
        HStack(spacing: 14) {
            Label {
                Text(toast.text).lineLimit(2)
            } icon: {
                Group { if let art = toast.detail.art { ModGlyph(art: art, size: 20) } else { Image(systemName: toast.symbol) } }
                    .foregroundStyle(toast.detail.tint.map(AnyShapeStyle.init) ?? AnyShapeStyle(.primary))
            }
            if let action = toast.action {
                Button(action: action.run) {
                    Text(action.title).fontWeight(.semibold).lineLimit(1).foregroundStyle(.tint).padding(.horizontal, 12).padding(.vertical, 6).background(.tint.opacity(0.16), in: .capsule).padding(8).contentShape(.rect)
                }
                .buttonStyle(.pressable)
                .padding(.vertical, -12)
                .padding(.trailing, -16)
            }
        }
        .font(.subheadline.weight(.medium))
        .padding(.horizontal, 18)
        .padding(.vertical, 12)
        .glassSurface()
        .padding(.horizontal, 24)
    }
}

/// 异步内容的三种样子
enum Loadable<Value> {
    case loading
    case ready(Value)
    case failed(ErrorKind)

    var value: Value? { if case .ready(let value) = self { value } else { nil } }
    var isLoading: Bool { if case .loading = self { true } else { false } }

    func map<Other>(_ change: (Value) -> Other) -> Loadable<Other> {
        switch self {
        case .loading: .loading
        case .ready(let value): .ready(change(value))
        case .failed(let kind): .failed(kind)
        }
    }
}

/// 列表里删东西的那一行。系统只把字变红，图标还是强调色，这里让它们一致
struct DestructiveLabelStyle: LabelStyle {
    func makeBody(configuration: Configuration) -> some View {
        Label { configuration.title } icon: { configuration.icon.foregroundStyle(.red) }
    }
}

extension LabelStyle where Self == DestructiveLabelStyle {
    static var destructive: DestructiveLabelStyle { .init() }
}
