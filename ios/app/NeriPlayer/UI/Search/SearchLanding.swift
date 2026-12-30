import NeriCore
import SwiftUI

/// 还没输入时的搜索页：最近搜过的、大家在搜的、分类
struct SearchLanding: View {
    let history: [String]
    let submit: (String) -> Void
    /// 传空表示全部清掉
    let forget: (String?) -> Void

    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @State private var hot: [HotSearch] = []
    @State private var showsAllHot = false
    @Environment(\.dynamicTypeSize) private var typeSize
    /// 名次那一栏的宽度
    @ScaledMetric(relativeTo: .subheadline) private var numerals = 20.0

    var body: some View {
        Group {
            if !history.isEmpty { recent }
            if !hot.isEmpty { trending }
            VStack(alignment: .leading, spacing: 12) {
                // 列表行里的 NavigationLink 会被系统加上箭头并挤到标题旁边
                SectionTitle("分类") { Button { router.open(.categories) } label: { Text("查看全部").easyToTap() }.buttonStyle(.borderless) }
                CategoryGrid(categories: MusicCategory.featured).padding(.horizontal, 20)
            }
            .padding(.bottom, 24)
        }
        .listRowInsets(.init(top: 10, leading: 0, bottom: 10, trailing: 0))
        .listRowSeparator(.hidden)
        .task {
            guard hot.isEmpty, let words = try? await app.core.hotSearches() else { return }
            withAnimation(Motion.gentle) { hot = words }
        }
    }

    private var recent: some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionTitle("最近搜索") { Button { forget(nil) } label: { Text("清除").easyToTap() } }
            ScrollView(.horizontal) {
                HStack(spacing: 8) {
                    ForEach(history, id: \.self) { word in Chip(title: Text(verbatim: word), isSelected: false) { submit(word) }
                            .contextMenu { Button("删除这条记录", systemImage: "trash", role: .destructive) { forget(word) } }
                    }
                }
            }
            .contentMargins(.horizontal, 20, for: .scrollContent)
            .scrollIndicators(.hidden)
        }
        .buttonStyle(.borderless)
    }

    private var trending: some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionTitle("大家在搜") {
                Button { withAnimation(Motion.gentle) { showsAllHot.toggle() } } label: { Text(showsAllHot ? "收起" : "展开").easyToTap() }
            }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: typeSize.isAccessibilitySize ? 300 : 150), spacing: 18, alignment: .leading)], alignment: .leading, spacing: 0) {
                ForEach(Array(hot.prefix(showsAllHot ? 20 : 8).enumerated()), id: \.element.word) { index, item in
                    Button { submit(item.word) } label: {
                        HStack(alignment: .firstTextBaseline, spacing: 10) {
                            Text(index + 1, format: .number)
                                .font(.subheadline.weight(.bold).monospacedDigit())
                                .foregroundStyle(index < 3 ? AnyShapeStyle(.tint) : AnyShapeStyle(.tertiary))
                                .frame(width: numerals, alignment: .leading)
                            Text(item.word).font(.subheadline).lineLimit(1)
                            if item.isRising { Image(systemName: "flame.fill").font(.caption2).foregroundStyle(.orange).accessibilityLabel("热门") }
                            Spacer(minLength: 0)
                        }
                        .padding(.vertical, 9)
                        .contentShape(.rect)
                        .foregroundStyle(Color.primary)
                    }
                }
            }
            .padding(.horizontal, 20)
        }
        .buttonStyle(.borderless)
    }
}

/// 网易云歌单的分类。`name` 是接口要的原文，界面上显示翻译
struct MusicCategory: Hashable, Identifiable {
    let name: String
    let title: LocalizedStringResource
    let symbol: String
    let color: UInt32

    var id: String { name }

    static func == (a: Self, b: Self) -> Bool { a.name == b.name }
    func hash(into hasher: inout Hasher) { hasher.combine(name) }

    static let groups: [(title: LocalizedStringKey, items: [MusicCategory])] = [
        ("语种", [
            .init(name: "华语", title: "华语", symbol: "globe.asia.australia.fill", color: 0xB3394F),
            .init(name: "欧美", title: "欧美", symbol: "globe.americas.fill", color: 0x3B5BA5),
            .init(name: "日语", title: "日语", symbol: "sun.max.fill", color: 0xB4532E),
            .init(name: "韩语", title: "韩语", symbol: "star.fill", color: 0x6A4BA8),
            .init(name: "粤语", title: "粤语", symbol: "building.2.fill", color: 0x8A3F6B)
        ]),
        ("风格", [
            .init(name: "流行", title: "流行", symbol: "music.mic", color: 0xBF3F70),
            .init(name: "摇滚", title: "摇滚", symbol: "guitars.fill", color: 0x8C3030),
            .init(name: "民谣", title: "民谣", symbol: "leaf.fill", color: 0x4B7A3A),
            .init(name: "电子", title: "电子", symbol: "waveform", color: 0x24708F),
            .init(name: "说唱", title: "说唱", symbol: "mic.fill", color: 0x4A4F5C),
            .init(name: "轻音乐", title: "轻音乐", symbol: "wind", color: 0x3E7F78),
            .init(name: "R&B/Soul", title: "R&B", symbol: "heart.fill", color: 0x7A3F8F),
            .init(name: "爵士", title: "爵士", symbol: "music.quarternote.3", color: 0x8F5B22),
            .init(name: "古典", title: "古典", symbol: "pianokeys", color: 0x5A5142),
            .init(name: "古风", title: "古风", symbol: "fan.fill", color: 0x9A4B3A),
            .init(name: "金属", title: "金属", symbol: "bolt.fill", color: 0x3C4048),
            .init(name: "后摇", title: "后摇", symbol: "mountain.2.fill", color: 0x44617A)
        ]),
        ("场景", [
            .init(name: "学习", title: "学习", symbol: "book.fill", color: 0x2F6E62),
            .init(name: "工作", title: "工作", symbol: "laptopcomputer", color: 0x4C5E8C),
            .init(name: "运动", title: "运动", symbol: "figure.run", color: 0xA85A12),
            .init(name: "驾车", title: "驾车", symbol: "car.fill", color: 0x35608F),
            .init(name: "旅行", title: "旅行", symbol: "airplane", color: 0x1F7A8C),
            .init(name: "清晨", title: "清晨", symbol: "sunrise.fill", color: 0xA9682A),
            .init(name: "夜晚", title: "夜晚", symbol: "moon.stars.fill", color: 0x3A3F7A),
            .init(name: "散步", title: "散步", symbol: "figure.walk", color: 0x55793B)
        ]),
        ("心情", [
            .init(name: "治愈", title: "治愈", symbol: "bandage.fill", color: 0x3F7F6B),
            .init(name: "放松", title: "放松", symbol: "cup.and.saucer.fill", color: 0x7D5F3C),
            .init(name: "伤感", title: "伤感", symbol: "cloud.rain.fill", color: 0x4A6077),
            .init(name: "快乐", title: "快乐", symbol: "face.smiling.fill", color: 0xA8611B),
            .init(name: "安静", title: "安静", symbol: "zzz", color: 0x565A86),
            .init(name: "浪漫", title: "浪漫", symbol: "sparkles", color: 0xA8436A)
        ]),
        ("主题", [
            .init(name: "ACG", title: "动漫游戏", symbol: "gamecontroller.fill", color: 0x8A4699),
            .init(name: "影视原声", title: "影视原声", symbol: "film.fill", color: 0x5C4A3D),
            .init(name: "经典", title: "经典", symbol: "opticaldisc.fill", color: 0x7A4A2B),
            .init(name: "翻唱", title: "翻唱", symbol: "arrow.triangle.2.circlepath", color: 0x406F86),
            .init(name: "钢琴", title: "钢琴", symbol: "pianokeys.inverse", color: 0x45505E),
            .init(name: "吉他", title: "吉他", symbol: "guitars", color: 0x8B5A2E)
        ])
    ]

    static let featured: [MusicCategory] = {
        let all = groups.flatMap(\.items)
        return ["华语", "欧美", "流行", "日语", "ACG", "摇滚", "民谣", "电子", "学习", "夜晚", "轻音乐", "影视原声"].compactMap { name in all.first { $0.name == name } }
    }()
}

struct CategoryGrid: View {
    let categories: [MusicCategory]
    @Environment(Router.self) private var router

    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: 12)], spacing: 12) {
            ForEach(categories) { category in
                Button { router.open(.category(category)) } label: {
                    ColorTile(title: Text(category.title), symbol: category.symbol, color: Color(hex: category.color), height: 78)
                }
                .buttonStyle(.pressable(0.96))
            }
        }
    }
}

struct CategoriesPage: View {
    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 28) {
                ForEach(Array(MusicCategory.groups.enumerated()), id: \.offset) { _, group in
                    VStack(alignment: .leading, spacing: 12) {
                        SectionTitle(group.title)
                        CategoryGrid(categories: group.items).padding(.horizontal, 20)
                    }
                }
            }
            .padding(.vertical, 12)
        }
        .navigationTitle("分类")
    }
}

/// 一个分类下的热门歌单，往下滑接着载入
struct CategoryPage: View {
    let category: MusicCategory
    let zoom: Namespace.ID
    @Environment(AppModel.self) private var app

    var body: some View {
        ScrollView {
            PagedContent(id: category.name, zoom: zoom) { page, _ in try await app.core.browse(category: category.name, page: page) }
        }
        .buildsRowMenusAtRest()
        .navigationTitle(Text(category.title))
    }
}
