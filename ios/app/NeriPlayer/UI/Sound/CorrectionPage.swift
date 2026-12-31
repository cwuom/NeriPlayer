import NeriCore
import SwiftUI

/// 耳机校正：把耳机本身的偏差调平。可以在线查型号、粘贴文本，也能自己加频段
struct CorrectionPage: View {
    @Environment(\.hasBackdrop) private var hasBackdrop
    @Environment(AppModel.self) private var app
    @State private var asksText = false
    @State private var editing: Int?

    var body: some View {
        @Bindable var sound = app.sound
        let bands = sound.shape.parametricBands
        Form {
            Section {
                Toggle("启用耳机校正", isOn: $sound.shape.parametricEnabled).disabled(bands.isEmpty)
            } footer: { Text(bands.isEmpty ? "先按型号找到你的耳机，或者自己加一个频段，就能打开。" : "按耳机型号把声音调得更接近标准，换风格预设时会保留。") }
            Section {
                NavigationLink { HeadphoneSearchPage().pageBackdrop(hasBackdrop) } label: { Label("按型号找耳机", systemImage: "magnifyingglass") }
                Button("导入 AutoEq 文本", systemImage: "doc.plaintext") { asksText = true }
            }
            Section {
                SoundSlider(title: "整体音量", note: "均衡器提升太多出现破音时，在这里整体调低一点", value: $sound.shape.preampDb, range: -12...6, step: 0.5, format: SoundFormat.decibels)
            }
            Section {
                ForEach(BandPlace.list(bands, editing: editing)) { place in
                    Button { editing = place.index } label: { BandRow(band: place.band) }.foregroundStyle(Color.primary)
                }
                .onDelete { sound.shape.parametricBands.remove(atOffsets: $0) }
                if bands.count < ToneBand.limit {
                    Button("添加频段", systemImage: "plus") {
                        var shape = sound.shape
                        shape.parametricBands.append(ToneBand())
                        shape.parametricEnabled = true
                        sound.shape = shape
                        editing = shape.parametricBands.count - 1
                    }
                }
                if !bands.isEmpty {
                    Button("清空", systemImage: "trash", role: .destructive) {
                        let before = sound.shape, output = sound.output
                        withAnimation(Motion.gentle) {
                            var shape = sound.shape
                            shape.parametricBands = []
                            shape.parametricEnabled = false
                            sound.shape = shape
                        }
                        app.show("校正频段已清空", symbol: "trash", action: .init(title: "撤销") {
                            // 只还校正频段，这几秒里动过的别的声音设置不能跟着退回去
                            withAnimation(Motion.gentle) {
                                app.sound.change(for: output) { ($0.parametricBands, $0.parametricEnabled) = (before.parametricBands, before.parametricEnabled) }
                            }
                        })
                    }
                }
            } header: { Text("校正频段") }
        }
        .navigationTitle("耳机校正")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $asksText) { CorrectionTextSheet() }
        // 音效按设备分开记，换了耳机，正在改的那一段就不是它的了
        .onChange(of: sound.output) { editing = nil }
        .sheet(item: .init(get: { editing.map(BandIndex.init) }, set: { editing = $0?.id })) { BandEditor(index: $0.id) }
    }
}

private struct BandIndex: Identifiable { let id: Int }

/// 列表里的一段。按内容认，删掉前面的，后面几段还是它们自己；一模一样的按第几个分
private struct BandPlace: Identifiable {
    struct ID: Hashable { let band: ToneBand; let copy: Int }
    let id: ID
    let index: Int
    let band: ToneBand

    /// 正在改的那一段一直是同一行，拖滑块时不会一下一下换成新的
    static func list(_ bands: [ToneBand], editing: Int?) -> [BandPlace] {
        var seen: [ToneBand: Int] = [:]
        return bands.enumerated().map { index, band in
            if index == editing { return BandPlace(id: ID(band: ToneBand(), copy: -1), index: index, band: band) }
            let copy = seen[band, default: 0]
            seen[band] = copy + 1
            return BandPlace(id: ID(band: band, copy: copy), index: index, band: band)
        }
    }
}

private struct BandRow: View {
    let band: ToneBand

    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(band.kind.title)
                Text(verbatim: "\(SoundFormat.frequency(band.frequencyHz)) · Q \(band.q.formatted(.number.precision(.fractionLength(0...2))))")
                    .font(.footnote.monospacedDigit()).foregroundStyle(.secondary)
            }
            Spacer()
            if band.kind.usesGain { Text(verbatim: SoundFormat.decibels(band.gainDb)).monospacedDigit().foregroundStyle(.secondary) }
        }
        .opacity(band.enabled ? 1 : 0.45)
        .contentShape(.rect)
    }
}

extension ToneBand.Kind {
    var title: LocalizedStringResource {
        switch self {
        case .peak: "峰值调节"
        case .lowShelf: "低频整体"
        case .highShelf: "高频整体"
        case .lowPass: "低通（去掉高频）"
        case .highPass: "高通（去掉低频）"
        case .notch: "陷波（去掉一个频率）"
        case .bandPass: "带通（只留一段）"
        }
    }
}

private struct BandEditor: View {
    let index: Int
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                if app.sound.shape.parametricBands.indices.contains(index) {
                    let band = Binding(
                        get: { app.sound.shape.parametricBands.indices.contains(index) ? app.sound.shape.parametricBands[index] : ToneBand() },
                        set: { if app.sound.shape.parametricBands.indices.contains(index) { app.sound.shape.parametricBands[index] = $0 } }
                    )
                    Section {
                        Toggle("启用这个频段", isOn: band.enabled)
                        Picker("类型", selection: band.kind) { ForEach(ToneBand.Kind.allCases, id: \.self) { Text($0.title).tag($0) } }
                    }
                    Section {
                        // 频率按听感是对数的，滑块也按对数走
                        SoundSlider(
                            title: "频率", value: .init(get: { log2(band.wrappedValue.frequencyHz / 20) }, set: { band.wrappedValue.frequencyHz = (20 * pow(2, $0)).rounded() }),
                            range: 0...log2(1000), step: 0.02, standard: log2(50)
                        ) { SoundFormat.frequency(20 * pow(2, $0)) }
                        if band.wrappedValue.kind.usesGain {
                            SoundSlider(title: "增益", value: band.gainDb, range: -24...24, step: 0.5, format: SoundFormat.decibels)
                        }
                        SoundSlider(title: "影响范围 Q（越大越窄）", value: band.q, range: 0.1...10, step: 0.05, standard: 0.707) { $0.formatted(.number.precision(.fractionLength(0...2))) }
                    }
                }
            }
            .navigationTitle("编辑频段")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }
}

private struct CorrectionTextSheet: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""

    var body: some View {
        NavigationStack {
            TextEditor(text: $text)
                .font(.footnote.monospaced())
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)
                .overlay(alignment: .topLeading) {
                    if text.isEmpty { Text("粘贴 ParametricEQ.txt 或 GraphicEQ 的内容").foregroundStyle(.tertiary).padding(.top, 8).padding(.leading, 5).allowsHitTesting(false) }
                }
                .padding(.horizontal, 16)
                .navigationTitle("导入 AutoEq 文本")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                    ToolbarItem(placement: .confirmationAction) { Button("导入") { apply() }.disabled(text.trimmed.isEmpty) }
                }
        }
    }

    private func apply() {
        guard app.announce(app.sound.importCorrection(text)) else { return }
        dismiss()
    }
}

private extension AppModel {
    /// 把导入结果说清楚，返回有没有导入成功
    func announce(_ result: (bands: Int, skipped: Int)?) -> Bool {
        guard let result else {
            show("没有找到可用的滤波器，请检查粘贴的内容", symbol: "exclamationmark.triangle")
            return false
        }
        if result.bands == 0 {
            show("已按曲线设置十段均衡器")
        } else if result.skipped > 0 {
            show("已导入 \(result.bands) 个校正频段，跳过 \(result.skipped) 个不支持的")
        } else {
            show("已导入 \(result.bands) 个校正频段")
        }
        return true
    }
}

/// 在 AutoEq 收录的几千副耳机里找型号
private struct HeadphoneSearchPage: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var keyword = ""
    @State private var results: [Headphone] = []
    @State private var phase = Phase.idle
    @State private var applying: String?

    @State private var attempt = 0
    /// 列表里是搜哪个词得到的
    @State private var found = ""

    /// 词已经改了，下面还是上一个词的结果，这时点下去会用错型号
    private var isStale: Bool { found != keyword.trimmed }

    private enum Phase: Equatable { case idle, loading, loaded, failed(ErrorKind) }

    var body: some View {
        List(results, id: \.path) { item in
            Button { apply(item) } label: {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(verbatim: item.name)
                        Text(verbatim: item.source).font(.footnote).foregroundStyle(.secondary)
                    }
                    Spacer()
                    if applying == item.path { ProgressView() }
                }
                .foregroundStyle(Color.primary)
                .contentShape(.rect)
            }
            .disabled(applying != nil || isStale)
            .opacity(isStale ? 0.4 : 1)
        }
        .overlay {
            switch phase {
            case .loading where results.isEmpty: ProgressView()
            case .failed(let kind): FailureView(kind: kind) { attempt += 1 }
            case .loaded where results.isEmpty: ContentUnavailableView("没有找到匹配的耳机", systemImage: "headphones", description: Text("换个型号试试，比如只输入数字和字母。"))
            case .idle: ContentUnavailableView("搜索耳机型号", systemImage: "headphones", description: Text("应用后会替换现在的校正频段和前级音量。"))
            default: EmptyView()
            }
        }
        .searchable(text: $keyword, placement: .navigationBarDrawer(displayMode: .always), prompt: "搜索耳机型号")
        .autocorrectionDisabled()
        .textInputAutocapitalization(.never)
        .navigationTitle("按型号找耳机")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: "\(attempt)-\(keyword)") {
            let wanted = keyword.trimmed
            guard !wanted.isEmpty else {
                results = []
                phase = .idle
                return
            }
            try? await Task.sleep(for: .milliseconds(300))
            guard !Task.isCancelled else { return }
            phase = .loading
            do {
                let next = try await app.core.sound.headphones(keyword: wanted)
                guard !Task.isCancelled else { return }
                (results, found, phase) = (next, wanted, .loaded)
            } catch { if !Task.isCancelled { (results, phase) = ([], .failed(error.kind)) } }
        }
    }

    private func apply(_ item: Headphone) {
        applying = item.path
        // 下载的工夫可能换了耳机，结果还是给点的时候那一副
        let request = app.sound.requestCorrection()
        Task {
            defer { applying = nil }
            let text = try? await app.core.sound.correctionText(headphone: item)
            guard app.sound.isWanted(request) else { return }
            guard let text else {
                return app.show("未能获取有效的校正参数", symbol: "exclamationmark.triangle")
            }
            if app.announce(app.sound.importCorrection(text, for: request.output)) { dismiss() }
        }
    }
}
