import NeriCore
import SwiftUI

/// 首页的私人漫游：选个心情或场景，一直放下去。点空白处看全部场景
struct RoamingCard: View {
    @Environment(AppModel.self) private var app
    @Environment(\.homeCardHeight) private var height
    @AppStorage("roaming.mode") private var saved = NeteaseRoamingModes.shared.DEFAULT.id
    @State private var showsModes = false

    /// 直接摆在卡片上的几个，和安卓一样，全部的在弹出页里
    private static let quick = ["DEFAULT", "FAMILIAR", "EXPLORE", "NIGHT_EMO", "RELAX", "FOCUS", "SLEEP_HELP", "EXERCISE", "CURE", "RAINY"]

    var body: some View {
        let state = app.roaming, mode = state.mode ?? NeteaseRoamingModes.shared.byId(id: saved) ?? NeteaseRoamingModes.shared.DEFAULT
        let shape = RoundedRectangle(cornerRadius: 22, style: .continuous), accent = app.accentColor, ink = accent.mix(with: .primary, by: 0.35)
        ZStack {
            Button { showsModes = true } label: {
                shape
                    .fill(LinearGradient(colors: [.wash(accent), .wash(accent, turn: 0.13)], startPoint: .topLeading, endPoint: .bottomTrailing))
                    .overlay { shape.strokeBorder(.primary.opacity(0.05), lineWidth: 0.5) }
            }
            .buttonStyle(.plain)
            .accessibilityLabel("全部场景")
            VStack(alignment: .leading, spacing: 16) {
                HStack(spacing: 12) {
                    glyph(state, ink)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("私人漫游").font(.headline).lineLimit(1)
                        // 有的语言这句很长，一行放不下
                        status(state, mode).font(.footnote).opacity(0.72).contentTransition(.opacity).lineLimit(2).minimumScaleFactor(0.9)
                    }
                    .foregroundStyle(ink)
                    Spacer(minLength: 0)
                    Color.clear.frame(width: 46, height: 46)
                }
                .padding(.horizontal, 16)
                .allowsHitTesting(false)
                .accessibilityElement(children: .combine)
                Spacer(minLength: 0)
                modes(state)
            }
            .overlay(alignment: .topTrailing) {
                Button { toggle(mode) } label: { PlayBadge(isOn: state.mode != nil && app.player.isPlaying, isBusy: state.isStarting) }
                    .buttonStyle(.pressable(0.88))
                    .disabled(state.isStarting)
                    .accessibilityLabel(state.mode == nil ? "开始漫游" : (app.player.isPlaying ? "暂停" : "播放"))
                    .padding(.trailing, 16)
            }
            .padding(.vertical, 16)
        }
        .frame(minHeight: height)
        .fixedSize(horizontal: false, vertical: true)
        .clipShape(shape)
        .animation(Motion.snappy, value: state)
        .sheet(isPresented: $showsModes) { RoamingSheet(current: state.mode, start: start) }
    }

    private func glyph(_ state: RoamingState, _ ink: Color) -> some View {
        ZStack {
            Circle().fill(Self.frost)
            if state.mode != nil { PlayingBars(isActive: app.player.isAdvancing, color: ink) } else { Image(systemName: "radio").font(.system(size: 18, weight: .semibold)).foregroundStyle(ink) }
        }
        .frame(width: 44, height: 44)
        .accessibilityHidden(true)
    }

    private func status(_ state: RoamingState, _ mode: NeteaseRoamingMode) -> Text {
        if state.isStarting { return Text("正在准备 · \(String(localized: mode.title))") }
        return state.mode == nil ? Text("选个心情或场景，一直听下去") : Text("正在漫游 · \(String(localized: mode.title))")
    }

    private func modes(_ state: RoamingState) -> some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                ForEach(Self.quick, id: \.self) { id in
                    if let item = NeteaseRoamingModes.shared.byId(id: id) {
                        Chip(title: Text(item.title), isSelected: state.mode?.id == id, idle: AnyShapeStyle(Self.frost)) { start(item) }
                    }
                }
                Chip(title: Text("全部场景"), isSelected: false, idle: AnyShapeStyle(Self.frost)) { showsModes = true }
            }
        }
        .contentMargins(.horizontal, 16, for: .scrollContent)
        .scrollIndicators(.hidden)
    }

    /// 渐变底上的小部件都垫半透明的页面底色，比压一层灰通透
    private static let frost = Color(.systemBackground).opacity(0.58)

    private func toggle(_ mode: NeteaseRoamingMode) {
        if app.roaming.mode == nil { start(mode) } else { app.player.togglePlay() }
    }

    private func start(_ mode: NeteaseRoamingMode) {
        saved = mode.id
        app.roam(mode)
    }
}

private struct PlayBadge: View {
    let isOn: Bool
    let isBusy: Bool
    @Environment(\.onAccent) private var onAccent

    var body: some View {
        ZStack {
            Circle().fill(.tint)
            if isBusy {
                ProgressView().tint(onAccent)
            } else {
                Image(systemName: isOn ? "pause.fill" : "play.fill")
                    .font(.system(size: 18, weight: .bold))
                    .contentTransition(.symbolEffect(.replace.downUp))
                    .foregroundStyle(onAccent)
            }
        }
        .frame(width: 46, height: 46)
    }
}

/// 全部漫游模式，按场景、情绪、曲风、语种分组
private struct RoamingSheet: View {
    let current: NeteaseRoamingMode?
    let start: (NeteaseRoamingMode) -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 24) {
                    Text("选定后会一直播放这个模式的歌，随时可以换").font(.subheadline).foregroundStyle(.secondary)
                    ForEach(NeteaseRoamingGroup.entries, id: \.name) { group in
                        VStack(alignment: .leading, spacing: 12) {
                            Text(title(group)).font(.headline)
                            FlowLayout {
                                ForEach(NeteaseRoamingModes.shared.inGroup(group: group), id: \.id) { mode in
                                    Chip(title: Text(mode.title), isSelected: mode.id == current?.id) {
                                        start(mode)
                                        dismiss()
                                    }
                                }
                            }
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(20)
            }
            .navigationTitle("私人漫游")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                if current != nil {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("结束漫游") {
                            app.core.roaming.stop()
                            dismiss()
                        }
                    }
                }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func title(_ group: NeteaseRoamingGroup) -> LocalizedStringKey {
        switch group {
        case .scene: "场景"
        case .mood: "情绪"
        case .genre: "曲风"
        case .language: "语种"
        default: "模式"
        }
    }
}

extension NeteaseRoamingMode {
    var title: LocalizedStringResource {
        switch id {
        case "FAMILIAR": "熟悉"
        case "EXPLORE": "探索"
        case "EXERCISE": "运动"
        case "FOCUS": "专注"
        case "SLEEP_HELP": "助眠"
        case "COMMUTE": "出行"
        case "TAKE_SHOWER": "洗澡"
        case "COFFEE_SHOP": "咖啡馆"
        case "RAINY": "雨天"
        case "GAMES": "游戏"
        case "DANCE": "舞蹈"
        case "NIGHT_EMO": "伤感"
        case "RELAX": "放松"
        case "CHEERFUL": "欢快"
        case "LYRICAL": "抒情"
        case "CURE": "治愈"
        case "SWEET": "情歌"
        case "INSPIRATIONAL": "励志"
        case "RHYTHM_BLUES": "R&B"
        case "RAP": "说唱"
        case "ELECTRONIC": "电音"
        case "ROCK": "摇滚"
        case "FOLK": "民谣"
        case "GUOFENG": "国风"
        case "LIGHT": "轻音乐"
        case "JAZZ": "爵士"
        case "GUDIAN": "古典"
        case "BLUE": "蓝调"
        case "PUNK": "放克"
        case "LATIN": "拉丁"
        case "COUNTRY": "乡村"
        case "K_POP": "K-Pop"
        case "ACG": "二次元"
        case "MANYAO": "慢摇 DJ"
        case "JINGDIAN": "经典"
        case "ORIGINAL_MUSICIAL": "宝藏原创"
        case "MUSICAL": "音乐剧"
        case "YINGSHI": "影视"
        case "CHINESE": "华语"
        case "ENGLISH": "欧美"
        case "YUEYU": "粤语"
        case "JAPANESE": "日语"
        case "FRANCH": "法语"
        case "GLOBAL": "全球"
        default: "默认"
        }
    }
}
