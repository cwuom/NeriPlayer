import Charts
import NeriCore
import SwiftUI

/// 听歌统计：听了多久、每天多少、听得最多的歌和歌手
struct ListeningPage: View {
    @Environment(AppModel.self) private var app
    @State private var period = ListeningPeriod()
    @State private var order = ListeningOrder.time
    @State private var report = Loadable<ListeningReport>.loading
    /// 页面上这份报告是哪一段的。换了时间以后，新的读出来之前还照旧的那一段来排
    @State private var shown = ListeningPeriod()
    /// 每读一次加一。点了重试又换了时间，先问的那次后回来也不算数
    @State private var turn = 0
    @State private var moods: MoodReport?
    @State private var lines: [String: SongMoodLine] = [:]
    @State private var showsAllSongs = false
    @State private var picksDates = false
    @State private var confirmsClear = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 28) {
                VStack(spacing: 10) {
                    Picker("时间范围", selection: .init(get: { period.unit }, set: { period = ListeningPeriod(unit: $0 ?? .week) })) {
                        ForEach(ListeningPeriod.Unit.allCases) { Text($0.title).tag(Optional($0)) }
                    }
                    .pickerStyle(.segmented)
                    switcher
                }
                .padding(.horizontal, 20)
                switch report {
                case .loading:
                    ProgressView().frame(maxWidth: .infinity).padding(.top, 120)
                case .failed(let kind):
                    FailureView(kind: kind) { Task { report = .loading; await load() } }.padding(.top, 60)
                case .ready(let value) where value.totalMs == 0 && value.playCount == 0:
                    ContentUnavailableView("这段时间还没有听歌", systemImage: "chart.bar", description: Text("放几首歌，这里就会有时长和排行")).padding(.top, 60)
                case .ready(let value):
                    if shown.isSingleDay { total(value) } else { ListeningChart(report: value, monthly: shown.isLong) }
                    summary(value)
                    if let moods, !moods.moods.isEmpty || moods.totalSongs > 0 { MoodSection(report: moods, range: shown.range) }
                    if !value.artists.isEmpty { artists(value) }
                    if !value.albums.isEmpty { albums(value) }
                    if value.totalMs > 0 {
                        HourChart(hours: value.hours.map(\.int64Value))
                        if value.activeDays > 1 { WeekdayChart(days: value.weekdays.map(\.int64Value)) }
                    }
                    if !value.songs.isEmpty { songs(value) }
                }
            }
            .padding(.vertical, 12)
        }
        .buildsRowMenusAtRest()
        .navigationTitle("听歌统计")
        .toolbar {
            Menu("更多", systemImage: "ellipsis") {
                Section("时间范围") {
                    ForEach([7, 30, 90, 180, 365], id: \.self) { days in
                        Button("最近 \(days) 天") { period = .recent(days) }
                    }
                    Button("自选日期…", systemImage: "calendar") { picksDates = true }
                }
                if let value = report.value, value.songCount > 0 {
                    let document = ListeningDocument(period: period) { [core = app.core, range = period.range] in try await core.listening(range: range, order: .time, limit: 100) }
                    ShareLink(item: document, preview: SharePreview(document.name)) { Label("导出听歌报告", systemImage: "square.and.arrow.up") }
                }
                Button("清空统计…", systemImage: "trash", role: .destructive) { confirmsClear = true }
            }
        }
        .sheet(isPresented: $picksDates) { DateRangeSheet { period = .dates($0) } }
        .alert("清空所有听歌统计？", isPresented: $confirmsClear) {
            Button("清空", role: .destructive) { app.perform { try await app.core.clearListening() } }
            Button("取消", role: .cancel) {}
        } message: { Text("时长、次数和排行都会清零，不能恢复。连接了同步的其他设备也会一起清掉。") }
        .task(id: Query(period: period, order: order, revision: app.activityRevision)) { await load() }
    }

    private struct Query: Equatable {
        var period: ListeningPeriod
        var order: ListeningOrder
        var revision: Int64
    }

    /// 左右翻到上一段、下一段日子
    private var switcher: some View {
        HStack {
            if period.unit != nil, period.unit != .all {
                Button { period = period.shifted(-1) } label: { Label("上一个时段", systemImage: "chevron.left").easyToTap(16) }
            }
            Text(period.title).font(.subheadline.weight(.medium)).monospacedDigit().contentTransition(.numericText()).frame(maxWidth: .infinity)
            if period.unit != nil, period.unit != .all {
                Button { period = period.shifted(1) } label: { Label("下一个时段", systemImage: "chevron.right").easyToTap(16) }.disabled(!period.canGoForward)
            }
        }
        .labelStyle(.iconOnly)
        .buttonStyle(.borderless)
        .frame(minHeight: 32)
        .animation(Motion.snappy, value: period)
        .haptic(.selection, trigger: period)
    }

    private func summary(_ value: ListeningReport) -> some View {
        EvenGrid(minimum: 104) {
            tile("播放次数", Text(Int(value.playCount), format: .number), "play.fill")
            tile("不同的歌", Text(Int(value.songCount), format: .number), "music.note")
            tile("歌手", Text(Int(value.artistCount), format: .number), "music.microphone")
            tile("专辑", Text(Int(value.albumCount), format: .number), "square.stack")
            if !shown.isSingleDay {
                tile("听歌天数", Text(Int(value.activeDays), format: .number), "calendar")
                tile("连续天数", Text(Int(value.streakDays), format: .number), "flame.fill")
                tile("平均每天", Text(listeningTime(value.averageDayMs)), "clock")
            }
            tile("平均每次", Text(listeningTime(value.averagePlayMs)), "timer")
        }
        .padding(.horizontal, 20)
    }

    private func total(_ value: ListeningReport) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(listeningTime(value.totalMs)).font(.system(size: 34, weight: .bold, design: .rounded)).contentTransition(.numericText())
            Text("总时长").font(.subheadline).foregroundStyle(.secondary)
        }
        .padding(.horizontal, 20)
    }

    private func tile(_ label: LocalizedStringKey, _ value: Text, _ symbol: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Image(systemName: symbol).font(.footnote.weight(.semibold)).foregroundStyle(.tint).frame(height: 18)
            value.font(.title3.weight(.bold).monospacedDigit()).contentTransition(.numericText()).lineLimit(1).minimumScaleFactor(0.6)
            Text(label).font(.caption).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(14)
        .background(.fill.quaternary, in: .rect(cornerRadius: 14, style: .continuous))
        .accessibilityElement(children: .combine)
    }

    private func artists(_ value: ListeningReport) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            SectionTitle("歌手排行")
            Rail(value.artists.prefix(12).enumerated(), id: \.element.name, spacing: 16) { index, artist in
                NavigationLink(value: Route.group(kind: .artist, name: artist.name, artist: "", includesHeard: true)) {
                    VStack(spacing: 8) {
                        CoverImage(reference: artist.coverUrl, size: 96, cornerRadius: 48, symbol: "music.microphone")
                            .overlay(alignment: .bottomTrailing) {
                                Text(index + 1, format: .number)
                                    .font(.caption.weight(.bold).monospacedDigit())
                                    .frame(minWidth: 24, minHeight: 24)
                                    .background(.background, in: .circle)
                            }
                        VStack(spacing: 2) {
                            Text(artist.name).font(.footnote.weight(.medium))
                            Text(listeningTime(artist.heardMs)).font(.caption).foregroundStyle(.secondary)
                        }
                        .lineLimit(1)
                    }
                    .frame(width: 96)
                }
                .buttonStyle(.pressable(0.95))
            }
        }
    }

    private func albums(_ value: ListeningReport) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            SectionTitle("专辑排行")
            Rail(value.albums.prefix(12), id: \.self) { album in
                NavigationLink(value: Route.group(kind: .album, name: album.name, artist: album.artist, includesHeard: true)) {
                    VStack(alignment: .leading, spacing: 8) {
                        CoverImage(reference: album.coverUrl, size: 118, cornerRadius: 12, symbol: "square.stack")
                        VStack(alignment: .leading, spacing: 2) {
                            Text(album.name).font(.footnote.weight(.medium))
                            Text(listeningTime(album.heardMs)).font(.caption).foregroundStyle(.secondary)
                        }
                        .lineLimit(1)
                    }
                    .frame(width: 118, alignment: .leading)
                }
                .buttonStyle(.pressable(0.95))
            }
        }
    }

    private func songs(_ value: ListeningReport) -> some View {
        let list = value.songs.map(\.song)
        return VStack(alignment: .leading, spacing: 12) {
            SectionTitle("歌曲排行") {
                HStack(spacing: 18) {
                    Menu {
                        Picker("排序", selection: $order) { ForEach(ListeningOrder.entries, id: \.name) { Text($0.title).tag($0) } }
                    } label: { Text(order.title) }
                    Button("播放全部") { app.player.play(list) }
                }
            }
            LazyVStack(spacing: 14) {
                ForEach(Array(value.songs.prefix(showsAllSongs ? 100 : 20).enumerated()), id: \.element.song.key) { index, item in
                    HStack(spacing: 10) {
                        Text(index + 1, format: .number)
                            .font(.subheadline.weight(.bold).monospacedDigit())
                            .foregroundStyle(index < 3 ? AnyShapeStyle(.tint) : AnyShapeStyle(.tertiary))
                            .lineLimit(1)
                            .minimumScaleFactor(0.6)
                            .dynamicTypeSize(...rankSize(index + 1))
                            .frame(width: 24)
                        VStack(alignment: .leading, spacing: 5) {
                            SongRow(song: item.song, detail: "\(measure(item)) · \(item.song.artist)") { app.player.play(list, at: index) }
                            if let line = lines[item.song.key] { MoodLine(line: line).padding(.leading, 60) }
                        }
                    }
                }
            }
            .padding(.leading, 16)
            .padding(.trailing, 12)
            if value.songs.count > 20 {
                Button(showsAllSongs ? "收起" : "查看前 \(value.songs.count) 首") { withAnimation(Motion.gentle) { showsAllSongs.toggle() } }
                    .font(.subheadline.weight(.medium))
                    .frame(maxWidth: .infinity, minHeight: 44)
            }
        }
    }

    /// 按什么排就写什么
    private func measure(_ item: ListenedSong) -> String {
        func day(_ ms: Int64) -> String { Date(timeIntervalSince1970: Double(ms) / 1000).formatted(.dateTime.year().month().day()) }
        return switch order {
        case .plays: String(localized: "\(Int(item.playCount)) 次")
        case .recent: day(item.lastPlayedAt)
        case .first where item.firstPlayedAt > 0: day(item.firstPlayedAt)
        default: listeningTime(item.heardMs)
        }
    }

    private func load() async {
        turn += 1
        let mine = turn
        do {
            let period = period
            async let feeling = app.core.insights.report(range: period.range)
            let value = try await app.core.listening(range: period.range, order: order, limit: 100)
            guard mine == turn else { return }
            // 刚打开时先给出时长，换时间时等心情也好了一起换，不让两段日子的数字混在一页上
            if report.value == nil || shown == period {
                shown = period
                withAnimation(Motion.gentle) { report = .ready(value) }
            }
            let mood = try? await feeling
            guard mine == turn else { return }
            withAnimation(Motion.gentle) { (shown, report, moods) = (period, .ready(value), mood) }
            let found = (try? await app.core.insights.lines(songs: value.songs.map(\.song))) ?? [:]
            guard mine == turn else { return }
            withAnimation(Motion.gentle) { lines = found }
        } catch { if !error.isCancellation, mine == turn { report = .failed(error.kind) } }
    }
}

private extension ListeningOrder {
    var title: LocalizedStringResource {
        switch self {
        case .plays: "按播放次数"
        case .recent: "按最近播放"
        case .first: "按首次播放"
        default: "按累计时长"
        }
    }
}

/// 总时长加每天（或每月）的柱子；按住某根柱子看那一天
private struct ListeningChart: View {
    let report: ListeningReport
    let monthly: Bool
    @State private var selection: Date?
    @State private var width: CGFloat = 0

    private struct Bar: Identifiable {
        var date: Date
        var heardMs: Int64
        var id: Date { date }
        var minutes: Double { Double(heardMs) / 60_000 }
    }

    private var unit: Calendar.Component { monthly ? .month : .day }

    private var bars: [Bar] {
        let calendar = Calendar.current
        // 天数按当地日期数，直接换成 UTC 零点再取年月日，不受时区影响
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = .gmt
        var bars: [Bar] = []
        for day in report.days {
            let parts = utc.dateComponents([.year, .month, .day], from: Date(timeIntervalSince1970: Double(day.day) * 86_400))
            guard let date = calendar.date(from: DateComponents(year: parts.year, month: parts.month, day: monthly ? 1 : parts.day)) else { continue }
            if let last = bars.last, last.date == date { bars[bars.count - 1].heardMs += day.heardMs } else { bars.append(Bar(date: date, heardMs: day.heardMs)) }
        }
        return bars
    }

    /// 从最近的一根往前，隔着取五个
    private func strided(_ dates: [Date]) -> [Date] {
        let step = Int((Double(dates.count) / 5).rounded(.up))
        return stride(from: dates.count - 1 - step / 2, through: 0, by: -step).map { dates[$0] }
    }

    private func middle(_ date: Date) -> Date {
        guard let span = Calendar.current.dateInterval(of: unit, for: date) else { return date }
        return span.start.addingTimeInterval(span.duration / 2)
    }

    var body: some View {
        let bars = bars
        let picked = selection.flatMap { date in bars.last { $0.date <= date } }
        // 大屏上只有几根柱子时不要跟着变胖
        let bar: MarkDimension = width / CGFloat(max(1, bars.count)) > 72 ? .fixed(44) : .ratio(0.62)
        VStack(alignment: .leading, spacing: 14) {
            VStack(alignment: .leading, spacing: 2) {
                Text(listeningTime(picked?.heardMs ?? report.totalMs)).font(.system(size: 34, weight: .bold, design: .rounded)).contentTransition(.numericText())
                Group {
                    if let picked {
                        Text(picked.date, format: monthly ? .dateTime.year().month(.wide) : .dateTime.month().day().weekday(.wide))
                    } else {
                        Text("总时长")
                    }
                }
                .font(.subheadline)
                .foregroundStyle(.secondary)
            }
            .animation(Motion.snappy, value: picked?.date)
            Chart(bars) { item in
                BarMark(x: .value("日期", item.date, unit: unit), y: .value("分钟", item.minutes), width: bar)
                    .clipShape(.rect(topLeadingRadius: 4, topTrailingRadius: 4))
                    .foregroundStyle(.tint)
                    .opacity(picked == nil || picked?.date == item.date ? 1 : 0.35)
                    .accessibilityLabel(Text(item.date, format: monthly ? .dateTime.year().month(.wide) : .dateTime.month().day()))
                    .accessibilityValue(listeningTime(item.heardMs))
            }
            .chartXSelection(value: $selection)
            .chartXAxis {
                // 柱子少时自动取的刻度会落在半天上，同一天写两遍；交给系统居中的话最后一根会偏，标在每根的正中间
                AxisMarks(values: (bars.count <= 12 ? bars.map(\.date) : strided(bars.map(\.date))).map(middle)) { _ in
                    if monthly {
                        AxisValueLabel(format: .dateTime.month(.abbreviated), anchor: .top, horizontalSpacing: 0)
                    } else if bars.count <= 7 {
                        AxisValueLabel(format: .dateTime.weekday(.narrow), anchor: .top, horizontalSpacing: 0)
                    } else {
                        AxisValueLabel(format: .dateTime.month(.defaultDigits).day(), anchor: .top, horizontalSpacing: 0)
                    }
                }
            }
            .chartYAxis {
                AxisMarks(position: .trailing, values: .automatic(desiredCount: 3)) { value in
                    AxisGridLine(stroke: .init(lineWidth: 0.5)).foregroundStyle(.quaternary)
                    AxisValueLabel { if let minutes = value.as(Double.self) { Text(listeningTime(Int64(minutes * 60_000))) } }
                }
            }
            .frame(height: 170)
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
            .haptic(.selection, trigger: picked?.date)
        }
        .padding(.horizontal, 20)
    }
}

/// 一天里几点听得多
private struct HourChart: View {
    let hours: [Int64]
    @State private var pointed: Double?
    private var picked: Int? { pointed.map { Int($0.rounded()) } }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            SectionTitle("什么时候听") {
                if let picked, hours.indices.contains(picked) {
                    Text(verbatim: "\(picked):00–\(picked + 1):00  \(listeningTime(hours[picked]))").foregroundStyle(.secondary).monospacedDigit()
                }
            }
            Chart(Array(hours.enumerated()), id: \.offset) { hour, heardMs in
                // 横轴是连续的数字，按比例给宽度画不出来，要写明每根柱子的四边
                RectangleMark(
                    xStart: .value("小时", Double(hour) - 0.32),
                    xEnd: .value("小时", Double(hour) + 0.32),
                    yStart: .value("分钟", 0),
                    yEnd: .value("分钟", Double(heardMs) / 60_000)
                )
                    .clipShape(.rect(topLeadingRadius: 3, topTrailingRadius: 3))
                    .foregroundStyle(.tint)
                    .opacity(picked == nil || picked == hour ? 1 : 0.35)
                    .accessibilityLabel(Text(verbatim: "\(hour):00"))
                    .accessibilityValue(listeningTime(heardMs))
            }
            .chartXSelection(value: $pointed)
            .chartXScale(domain: -0.5...23.5)
            .chartXAxis {
                AxisMarks(values: [0, 6, 12, 18]) { value in
                    AxisValueLabel(anchor: .top) { if let hour = value.as(Int.self) { Text(verbatim: "\(hour):00") } }
                }
            }
            .chartYAxis(.hidden)
            .frame(height: 110)
            .padding(.horizontal, 20)
            .haptic(.selection, trigger: picked)
        }
    }
}

/// 一周里哪天听得多，从用户习惯的那一天排起
private struct WeekdayChart: View {
    /// 星期一在最前面
    let days: [Int64]

    var body: some View {
        // 系统的星期从周日算 1
        let first = (Calendar.current.firstWeekday + 5) % 7, order = (0..<7).map { ($0 + first) % 7 }
        let names = Calendar.current.shortStandaloneWeekdaySymbols, most = max(1, days.max() ?? 1)
        VStack(alignment: .leading, spacing: 12) {
            SectionTitle("星期几听得多")
            VStack(spacing: 10) {
                ForEach(order.filter(days.indices.contains), id: \.self) { day in
                    HStack(spacing: 12) {
                        Text(verbatim: names[(day + 1) % 7]).font(.subheadline).foregroundStyle(.secondary).frame(width: 40, alignment: .leading)
                        GeometryReader { proxy in
                            let share = Double(days[day]) / Double(most)
                            Capsule().fill(.tint.opacity(days[day] == most ? 1 : 0.45)).frame(width: days[day] == 0 ? 0 : max(6, proxy.size.width * share))
                        }
                        .frame(height: 8)
                        Text(listeningTime(days[day])).font(.footnote).foregroundStyle(.secondary).monospacedDigit().frame(minWidth: 64, alignment: .trailing)
                    }
                    .accessibilityElement(children: .combine)
                }
            }
            .padding(.horizontal, 20)
        }
    }
}

/// 听歌情绪：一条光谱画出各种情绪占了多少，点一种就列出听得最多的几首
private struct MoodSection: View {
    let report: MoodReport
    let range: ListeningRange?
    @State private var selection: Mood?
    @Environment(AppModel.self) private var app

    var body: some View {
        let known = report.moods.compactMap { item in Mood(rawValue: item.mood).map { (mood: $0, time: item) } }
        // 不到 1% 的窄得看不清，并成一段；只有一种不够时就不用并了
        let listed = known.filter { $0.time.share >= 0.01 }, shown = known.count - listed.count <= 1 ? known : listed
        let picked = shown.first { $0.mood == selection }
        VStack(alignment: .leading, spacing: 14) {
            SectionTitle("听歌情绪") {
                if report.totalSongs > 0 { Text("认出 \(report.analyzedSongs)/\(report.totalSongs) 首").font(.footnote).foregroundStyle(.secondary).monospacedDigit() }
            }
            if shown.isEmpty {
                Text("播放过的歌会慢慢认出情绪，过几天再来看").font(.subheadline).foregroundStyle(.secondary).padding(.horizontal, 20)
            } else {
                let rest = known.reduce(0) { $0 + Double($1.time.share) } - shown.reduce(0) { $0 + Double($1.time.share) }
                MoodSpectrum(parts: shown.map { ($0.mood, Double($0.time.share)) }, rest: known.count > shown.count ? max(0, rest) : 0, selection: $selection)
                    .padding(.horizontal, 20)
                FlowLayout {
                    ForEach(shown, id: \.mood) { item in
                        Button { withAnimation(Motion.gentle) { selection = selection == item.mood ? nil : item.mood } } label: {
                            MoodChip(mood: item.mood, share: Double(item.time.share), isSelected: item.mood == selection)
                        }
                        .buttonStyle(.pressable(0.95))
                        .accessibilityAddTraits(item.mood == selection ? .isSelected : [])
                    }
                }
                .padding(.horizontal, 20)
                if let picked { tracks(picked.mood, picked.time) }
            }
            if !report.tags.isEmpty {
                FlowLayout { ForEach(report.tags.prefix(16), id: \.tag) { TagChip(text: $0.tag, count: Int($0.songCount)) } }.padding(.horizontal, 20)
            }
        }
        .haptic(.selection, trigger: selection)
    }

    private func tracks(_ mood: Mood, _ time: MoodTime) -> some View {
        let songs = time.songs.map(\.song)
        return VStack(alignment: .leading, spacing: 12) {
            ForEach(Array(time.songs.prefix(5).enumerated()), id: \.element.song.key) { index, item in
                SongRow(song: item.song, detail: "\(listeningTime(item.heardMs)) · \(item.song.artist)") { app.player.play(songs, at: index) }
            }
            if songs.count > 5 {
                NavigationLink(value: Route.mood(mood.rawValue, range: range)) {
                    Text("查看全部 \(songs.count) 首").font(.subheadline.weight(.medium)).frame(maxWidth: .infinity, minHeight: 40)
                }
            }
        }
        .padding(.leading, 20)
        .padding(.trailing, 12)
        .id(mood)
        .transition(.opacity)
    }
}

/// 排行里一首歌的情绪和曲风，放在歌手名下面
private struct MoodLine: View {
    let line: SongMoodLine

    var body: some View {
        HStack(spacing: 10) {
            ForEach(line.moods.compactMap(Mood.init), id: \.self) { mood in
                HStack(spacing: 5) {
                    MoodGlyph(mood: mood)
                    Text(mood.title)
                }
            }
            if let tag = line.tag { Text(tag) }
        }
        .font(.caption)
        .foregroundStyle(.secondary)
        .lineLimit(1)
        .accessibilityElement(children: .combine)
    }
}

/// 不到一分钟也写成一分钟以内，不显示零
nonisolated func listeningTime(_ ms: Int64) -> String {
    let minutes = Int(ms / 60_000)
    if minutes == 0 { return ms > 0 ? String(localized: "不到 1 分钟") : Duration.seconds(0).formatted(.units(allowed: [.minutes], width: .abbreviated)) }
    return Duration.seconds(minutes * 60).formatted(.units(allowed: [.hours, .minutes], width: .abbreviated, maximumUnitCount: 2))
}
