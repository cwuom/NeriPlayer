import NeriCore
import SwiftUI

/// 睡眠定时：拨刻度选任意分钟，或者放完这首、放完列表就停
struct SleepTimerSheet: View {
    @Environment(AppModel.self) private var app
    @Environment(\.onAccent) private var onAccent
    @Environment(\.dismiss) private var dismiss
    @State private var minutes = 30
    private let quick = [15, 30, 45, 60, 90]

    var body: some View {
        @Bindable var settings = app.settings
        NavigationStack {
            Form {
                if app.player.hasSleepTimer { running }
                Section {
                    VStack(spacing: 14) {
                        HStack(alignment: .firstTextBaseline, spacing: 6) {
                            Text(minutes, format: .number).font(.system(size: 52, weight: .semibold, design: .rounded)).monospacedDigit().contentTransition(.numericText(value: Double(minutes)))
                            Text("分钟").font(.title3).foregroundStyle(.secondary)
                        }
                        .animation(Motion.snappy, value: minutes)
                        MinuteRuler(minutes: $minutes)
                        HStack(spacing: 8) {
                            ForEach(quick, id: \.self) { value in
                                Button { withAnimation(Motion.gentle) { minutes = value } } label: {
                                    Text(value, format: .number).font(.subheadline.weight(.medium).monospacedDigit())
                                        .foregroundStyle(minutes == value ? AnyShapeStyle(onAccent) : AnyShapeStyle(.primary))
                                        .frame(maxWidth: .infinity, minHeight: 34)
                                        .background(minutes == value ? AnyShapeStyle(.tint) : AnyShapeStyle(.fill.tertiary), in: .capsule)
                                }
                                .buttonStyle(.pressable)
                                .accessibilityLabel("\(value) 分钟")
                                .accessibilityAddTraits(minutes == value ? .isSelected : [])
                            }
                        }
                    }
                    .padding(.vertical, 8)
                    if hasEnd { Toggle("到点后播完这首再停", isOn: $settings.playback.sleepFinishesSong) }
                    Button("开始倒计时") {
                        settings.playback.sleepMinutes = minutes
                        app.core.player.sleepAfter(minutes: Int32(minutes), finishesSong: hasEnd && settings.playback.sleepFinishesSong)
                        dismiss()
                    }
                    .frame(maxWidth: .infinity)
                    .fontWeight(.semibold)
                } footer: { TimelineView(.everyMinute) { _ in Text("\(Date.now.addingTimeInterval(Double(minutes) * 60).formatted(date: .omitted, time: .shortened)) 停止播放") } }
                if hasEnd {
                    Section {
                        row("播放完当前歌曲后停止", symbol: "music.note", isOn: app.player.sleepsAtTrackEnd) { app.core.player.sleepAtTrackEnd() }
                        row("播放完播放列表后停止", symbol: "list.bullet", isOn: app.player.sleepsAtQueueEnd) { app.core.player.sleepAtQueueEnd() }
                    }
                }
            }
            .navigationTitle("睡眠定时")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("关闭", systemImage: "xmark") { dismiss() } } }
        }
        .presentationDetents([.fraction(0.72), .large])
        .presentationDragIndicator(.visible)
        .onAppear { minutes = settings.playback.sleepMinutes }
    }

    /// 电台放不到头，等不来“播完”
    private var hasEnd: Bool { app.player.song?.isStation != true }

    private var running: some View {
        Section {
            HStack {
                VStack(alignment: .leading, spacing: 3) {
                    Text("定时器运行中").font(.subheadline).foregroundStyle(.secondary)
                    Group {
                        if let end = app.player.sleepAt {
                            Text(timerInterval: Date.now...max(.now, end), countsDown: true).font(.title2.weight(.semibold).monospacedDigit())
                        } else {
                            Text(app.player.sleepsAtQueueEnd ? "播放完播放列表后停止" : "播放完当前歌曲后停止").font(.headline)
                        }
                    }
                    if app.player.sleepAt != nil, app.player.sleepFinishesSong { Text("到点后播完这首再停").font(.footnote).foregroundStyle(.secondary) }
                }
                Spacer()
                Button("取消定时器", role: .destructive) { withAnimation(Motion.gentle) { app.core.player.cancelSleep() } }
                    .buttonStyle(.bordered)
                    .buttonBorderShape(.capsule)
                    .oneLine()
            }
        }
    }

    private func row(_ title: LocalizedStringKey, symbol: String, isOn: Bool, action: @escaping () -> Void) -> some View {
        Button {
            action()
            dismiss()
        } label: {
            HStack {
                Label(title, systemImage: symbol)
                Spacer()
                if isOn { Image(systemName: "checkmark").foregroundStyle(.tint) }
            }
            .contentShape(.rect)
        }
        .foregroundStyle(Color.primary)
    }
}

/// 可以拨动的刻度尺，每格一分钟，五分钟一道长线
private struct MinuteRuler: View {
    @Binding var minutes: Int
    @State private var position: Int?
    /// 刻度上面那行数字要的高度
    @ScaledMetric(relativeTo: .caption2) private var numerals = 19.0
    private static let range = 1...180
    private static let step: CGFloat = 10

    var body: some View {
        GeometryReader { proxy in
            ScrollView(.horizontal) {
                LazyHStack(alignment: .bottom, spacing: 0) {
                    ForEach(Self.range, id: \.self) { value in
                        let isLong = value % 5 == 0
                        VStack(spacing: 5) {
                            if value % 15 == 0 {
                                Text(value, format: .number).font(.caption2.monospacedDigit()).foregroundStyle(.secondary).fixedSize().frame(width: Self.step)
                            }
                            Capsule().fill(.primary.opacity(isLong ? 0.5 : 0.2)).frame(width: 2, height: isLong ? 22 : 13)
                        }
                        .frame(width: Self.step, height: 27 + numerals, alignment: .bottom)
                    }
                }
                .scrollTargetLayout()
            }
            .scrollIndicators(.hidden)
            .scrollTargetBehavior(.viewAligned(limitBehavior: .never))
            .scrollPosition(id: $position, anchor: .center)
            .contentMargins(.horizontal, (proxy.size.width - Self.step) / 2, for: .scrollContent)
        }
        .frame(height: 27 + numerals)
        .overlay(alignment: .bottom) { Capsule().fill(.tint).frame(width: 3, height: 32).allowsHitTesting(false) }
        .mask { LinearGradient(stops: [.init(color: .clear, location: 0), .init(color: .black, location: 0.2), .init(color: .black, location: 0.8), .init(color: .clear, location: 1)], startPoint: .leading, endPoint: .trailing) }
        .onAppear { position = minutes }
        .onChange(of: position) { _, value in if let value, value != minutes { minutes = value } }
        .onChange(of: minutes) { _, value in if value != position { withAnimation(Motion.gentle) { position = value } } }
        .haptic(.selection, trigger: minutes)
        .accessibilityElement()
        .accessibilityLabel("倒计时")
        .accessibilityValue("\(minutes) 分钟")
        .accessibilityAdjustableAction { direction in minutes = min(Self.range.upperBound, max(Self.range.lowerBound, minutes + (direction == .increment ? 5 : -5))) }
    }
}
