import NeriCore
import SwiftUI

/// 局域网一起听：没进房间时是开房间和附近的房间，进了以后是房间本身
struct LanSections: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        if app.lan.isActive { LanRoomSections(state: app.lan.state) } else { LanLobbySections() }
    }
}

// MARK: 还没进房间

private struct LanLobbySections: View {
    @Environment(AppModel.self) private var app
    @Environment(\.onAccent) private var onAccent
    @State private var name = ""
    @State private var address = ""
    @State private var showsManual = false

    var body: some View {
        let lan = app.lan
        // 两种房间都要管着播放器，只能选一边
        let isBlocked = app.together.isActive
        Section {
            VStack(spacing: 14) {
                Image(systemName: "wifi").font(.system(size: 34, weight: .semibold)).foregroundStyle(.tint).frame(height: 44).accessibilityHidden(true)
                VStack(spacing: 4) {
                    Text("同一个 Wi-Fi 一起听").font(.title3.weight(.semibold))
                    Text("几台设备连着同一个 Wi-Fi，一起出声。歌由房主分享，其他人不用登录任何平台").font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                }
                Button { lan.host(as: name) } label: { Text("用当前歌曲创建房间").fontWeight(.semibold).padding(.horizontal, 12).foregroundStyle(onAccent) }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.large)
                    .buttonBorderShape(.capsule)
                    .disabled(!app.player.hasSong || isBlocked)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 10)
        } footer: {
            VStack(alignment: .leading, spacing: 6) {
                LanProblem()
                if isBlocked { Text("先离开远程房间，才能用同一个 Wi-Fi 一起听") } else if !app.player.hasSong { Text("先放一首歌，再开房间") }
            }
        }
        Section("昵称") { LanNameField(name: $name) }
        Section {
            if lan.nearby.isEmpty {
                HStack(spacing: 10) {
                    ProgressView()
                    Text("还没找到房间，也可以手动填房主屏幕上的地址").font(.subheadline).foregroundStyle(.secondary)
                }
            }
            ForEach(lan.nearby, id: \.id) { room in
                HStack(spacing: 12) {
                    MemberBadge(name: room.name, color: MemberBadge.colors(for: [room.id])[room.id] ?? 0, size: 34)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(verbatim: room.name)
                        Text(verbatim: room.address).font(.footnote.monospacedDigit()).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button("加入") { lan.join(room, as: name) }.buttonStyle(.bordered).buttonBorderShape(.capsule).disabled(isBlocked).oneLine()
                }
                .transition(.opacity)
            }
            DisclosureGroup("手动加入", isExpanded: $showsManual) {
                HStack {
                    TextField("房主的地址和端口", text: $address, prompt: Text(verbatim: "192.168.1.2:39001"))
                        .keyboardType(.numbersAndPunctuation)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .submitLabel(.join)
                        .onSubmit(join)
                    Button("加入", action: join).buttonStyle(.bordered).buttonBorderShape(.capsule).disabled(address.trimmed.isEmpty || isBlocked).oneLine()
                }
            }
        } header: { Text("附近房间") } footer: { Text("第一次使用时系统会询问能否访问本地网络，要允许才找得到房间") }
        .task { await lan.search() }
    }

    private func join() { app.lan.join(address: address.trimmed, as: name) }
}

/// 局域网里的名字，和云端的各记各的，最多 24 个字
struct LanNameField: View {
    @Binding var name: String
    @Environment(AppModel.self) private var app
    @FocusState private var isFocused: Bool

    var body: some View {
        TextField("昵称", text: $name)
            .submitLabel(.done)
            .focused($isFocused)
            .autocorrectionDisabled()
            .onChange(of: name) { _, value in if value.count > 24 { name = String(value.prefix(24)) } }
            .onChange(of: isFocused) { _, focused in if !focused, !name.trimmed.isEmpty { app.lan.rename(name.trimmed) } }
            // 别的页面上也能改这个名字
            .onChange(of: app.lan.savedName) { _, saved in if !isFocused, let saved { name = saved } }
            .task {
                await app.lan.load()
                if name.isEmpty { name = app.lan.savedName ?? "" }
            }
    }
}

// MARK: 房间里

private struct LanRoomSections: View {
    let state: LanState
    @Environment(AppModel.self) private var app
    @Environment(\.onAccent) private var onAccent
    @State private var confirmsLeaving = false
    @State private var showsAdvanced = false

    var body: some View {
        let lan = app.lan
        Section {
            VStack(spacing: 14) {
                VStack(spacing: 6) {
                    HStack(spacing: 8) {
                        Text(verbatim: state.roomName ?? "NeriPlayer").font(.title3.weight(.semibold)).lineLimit(1)
                        Text(state.isHost ? "房主" : "成员").font(.caption.weight(.semibold)).foregroundStyle(.secondary).padding(.horizontal, 8).padding(.vertical, 3).background(.quaternary, in: .capsule)
                    }
                    LanConnectionLine(state: state)
                }
                HStack(spacing: 12) {
                    CoverImage(reference: app.player.song?.coverUrl, size: 52, cornerRadius: 9)
                    VStack(alignment: .leading, spacing: 2) {
                        if let title = state.songTitle {
                            Text(verbatim: title).font(.headline)
                            Text(verbatim: state.songArtist).font(.subheadline).foregroundStyle(.secondary)
                        } else { Text("等房主选歌").foregroundStyle(.secondary) }
                    }
                    .lineLimit(1)
                    Spacer(minLength: 0)
                }
                LanPlaybackLine(state: state)
                HStack(spacing: 12) {
                    Button { lan.togglePlay() } label: {
                        ZStack {
                            Label(state.pausesOnTap ? "暂停" : "播放", systemImage: state.pausesOnTap ? "pause.fill" : "play.fill")
                                .contentTransition(.symbolEffect(.replace))
                                .fontWeight(.semibold)
                                .opacity(state.isPreparing ? 0 : 1)
                            if state.isPreparing { ProgressView().tint(onAccent) }
                        }
                        .foregroundStyle(onAccent)
                        .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(!state.canPlayPause || state.songTitle == nil)
                    Button { lan.sync() } label: { Label("重新同步", systemImage: "arrow.triangle.2.circlepath").frame(maxWidth: .infinity) }.buttonStyle(.bordered).disabled(!state.isSynced)
                }
                .lineLimit(1)
                .minimumScaleFactor(0.7)
                .controlSize(.large)
                .buttonBorderShape(.capsule)
            }
            .padding(.vertical, 10)
        } footer: { LanProblem() }

        LanPeopleSection(state: state)
        Section {
            LanVolumeRow(volume: state.volume) { lan.setVolume($0) }.disabled(!state.canSetVolume)
        } header: { Text("所有设备的音量") } footer: {
            if state.canSetVolume { Text("一起调房间里所有设备。iPhone 和 iPad 只改 NeriPlayer 自己的音量，系统音量不变") } else { Text("房主允许以后，你也能调所有设备的音量") }
        }
        if state.isHost { LanRulesSection(rules: state.rules) }
        Section {
            DisclosureGroup("高级", isExpanded: $showsAdvanced) {
                LanNudgeRow(nudgeMs: Int(state.nudgeMs))
                if !state.address.isEmpty {
                    LabeledContent("房主的地址和端口") { Text(verbatim: state.address).monospacedDigit().textSelection(.enabled) }
                }
            }
        } footer: { Text("歌由房主边缓冲边分享，大家要留在同一个 Wi-Fi 里。在房间里，音效、变速、淡入淡出和人声分离都不生效") }
        Section {
            Button(state.isHost ? "关闭房间" : "离开房间", role: .destructive) {
                if state.isHost, state.people.count > 1 { confirmsLeaving = true } else { lan.leave() }
            }
            .confirmationDialog("关闭房间？", isPresented: $confirmsLeaving, titleVisibility: .visible) {
                Button("关闭房间", role: .destructive) { lan.leave() }
            } message: { Text("你是房主，离开后房间会关闭，其他人也会退出") }
        }
    }
}

private struct LanConnectionLine: View {
    let state: LanState

    var body: some View {
        HStack(spacing: 7) {
            Circle().fill(state.isSynced ? .green : .orange).frame(width: 8, height: 8).modifier(Pulse(isActive: !state.isSynced))
            Group {
                switch state.phase {
                case .online: if state.rttMs > 0 { Text("已连接 · \(Int(state.rttMs)) ms") } else { Text("已连接") }
                case .syncing: Text("正在对时…")
                case .reconnecting: Text("连接中断，正在重连…")
                default: Text("正在连接…")
                }
            }
            .font(.subheadline.monospacedDigit())
            .foregroundStyle(.secondary)
            .contentTransition(.opacity)
        }
        .animation(Motion.gentle, value: state.phase)
    }
}

/// 房间在放、停着，还是在等谁
private struct LanPlaybackLine: View {
    let state: LanState

    var body: some View {
        VStack(spacing: 2) {
            if state.isSuspended {
                Text("本机音频已中断，点「重新同步」可再次跟随房间播放。").foregroundStyle(.orange)
            } else if state.isPreparing {
                Text("准备好了 \(Int(state.readyCount)) / \(state.people.count) 台").monospacedDigit()
                if !state.waitingFor.isEmpty { Text("等待：\(state.waitingFor.formatted(.list(type: .and)))").lineLimit(2) }
            } else if state.songTitle != nil {
                Text(state.isPlaying ? "房间正在播放" : "房间已暂停")
            }
        }
        .font(.footnote)
        .foregroundStyle(.secondary)
        .multilineTextAlignment(.center)
        .frame(maxWidth: .infinity)
        .contentTransition(.opacity)
        .animation(Motion.gentle, value: state.isPreparing)
    }
}

private struct LanPeopleSection: View {
    let state: LanState
    @Environment(AppModel.self) private var app

    var body: some View {
        let colors = MemberBadge.colors(for: state.people.map(\.id))
        Section {
            ForEach(state.people, id: \.id) { person in
                VStack(alignment: .leading, spacing: 8) {
                    HStack(spacing: 12) {
                        MemberBadge(name: person.name, color: colors[person.id] ?? 0, size: 34)
                        Text(verbatim: person.name)
                        Spacer()
                        Group {
                            if person.isMe { Text("本机") } else if person.isHost { Text("房主") } else { Text("成员") }
                        }
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                    }
                    if person.canSetVolume { LanVolumeRow(volume: person.volume) { app.lan.setVolume($0, of: person) } }
                }
                .alignmentGuide(.listRowSeparatorLeading) { _ in 46 }
            }
        } header: { Text("成员和音量 · \(state.people.count) 台") } footer: { Text("安卓手机改的是系统媒体音量，iPhone 和 iPad 改的是 NeriPlayer 自己的音量") }
    }
}

/// 拖动时先跟手，隔一小会儿才告诉房间，免得一次拖动发出几十条
private struct LanVolumeRow: View {
    let volume: Float
    let change: (Float) -> Void
    @State private var value: Float = 1
    @State private var isDragging = false
    @State private var sending: Task<Void, Never>?

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: "speaker.fill").foregroundStyle(.secondary)
            Slider(value: $value, in: 0...1) { Text("音量") } onEditingChanged: { editing in
                isDragging = editing
                if !editing { finish() }
            }
            Text(verbatim: value.formatted(.percent.precision(.fractionLength(0)))).font(.footnote.monospacedDigit()).foregroundStyle(.secondary).frame(width: 42, alignment: .trailing)
        }
        .onAppear { value = volume }
        .onChange(of: volume) { _, now in if !isDragging { withAnimation(Motion.snappy) { value = now } } }
        .onChange(of: value) { _, _ in if isDragging { send() } }
    }

    private func send() {
        guard sending == nil else { return }
        sending = Task {
            try? await Task.sleep(for: .milliseconds(150))
            guard !Task.isCancelled else { return }
            change(value)
            sending = nil
        }
    }

    private func finish() {
        sending?.cancel()
        sending = nil
        change(value)
    }
}

struct LanNudgeRow: View {
    let nudgeMs: Int
    @Environment(AppModel.self) private var app
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("微调这台设备的快慢")
                Spacer()
                Text("\(nudgeMs) ms").monospacedDigit().foregroundStyle(.secondary).contentTransition(.numericText(value: Double(nudgeMs))).animation(Motion.snappy, value: nudgeMs)
                Button("归零") { app.lan.nudge(by: -nudgeMs) }.disabled(nudgeMs == 0).oneLine()
            }
            // 字很大时六个一行看不清，分成慢和快两行
            let row = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: 6)) : AnyLayout(HStackLayout(spacing: 6))
            row {
                ForEach([[-100, -50, -10], [10, 50, 100]], id: \.self) { steps in
                    HStack(spacing: 6) {
                        ForEach(steps, id: \.self) { step in
                            Button { app.lan.nudge(by: step) } label: {
                                Text(verbatim: step.formatted(.number.sign(strategy: .always()))).font(.footnote.monospacedDigit()).lineLimit(1).minimumScaleFactor(0.7).frame(maxWidth: .infinity)
                            }
                            .buttonStyle(.bordered)
                        }
                    }
                }
            }
            Text("比别人慢就点正数，比别人快就点负数。改完大家会重新对齐一次").font(.footnote).foregroundStyle(.secondary)
        }
        .buttonStyle(.borderless)
        .padding(.vertical, 4)
    }
}

/// 房主随时能改；不在房间里时改的是下次开房间用的
struct LanRulesSection: View {
    let rules: LanRules
    @Environment(AppModel.self) private var app

    var body: some View {
        Section {
            Toggle("播放", isOn: binding(rules.playPause) { LanRules(playPause: $0, queue: rules.queue, volume: rules.volume) })
            Toggle("切歌、队列和进度", isOn: binding(rules.queue) { LanRules(playPause: rules.playPause, queue: $0, volume: rules.volume) })
            Toggle("音量", isOn: binding(rules.volume) { LanRules(playPause: rules.playPause, queue: rules.queue, volume: $0) })
        } header: { Text("其他人能做什么") } footer: { Text("允许成员播放、编辑队列、切歌、跳转进度和调节音量") }
    }

    private func binding(_ value: Bool, _ change: @escaping (Bool) -> LanRules) -> Binding<Bool> {
        .init(get: { value }, set: { app.lan.change(change($0)) })
    }
}

private struct LanProblem: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        if let problem = app.lan.state.problem { Label { Text(LanModel.text(problem)) } icon: { Image(systemName: "exclamationmark.triangle") }.foregroundStyle(.red) }
    }
}

/// 播放页顶上那一条，点一下打开面板
struct LanPill: View {
    let state: LanState
    let open: () -> Void

    var body: some View {
        Button(action: open) {
            HStack(spacing: 6) {
                Image(systemName: "wifi").font(.system(size: 12, weight: .semibold)).symbolEffect(.variableColor.iterative, isActive: !state.isSynced)
                if state.isSynced { Text("同一 Wi-Fi · \(state.people.count) 台").contentTransition(.numericText()) } else { Text("正在连接…") }
            }
            .font(.footnote.weight(.semibold))
            .padding(.horizontal, 12)
            .frame(height: 30)
            .background(.white.opacity(0.16), in: .capsule)
            .contentShape(.capsule)
        }
        .animation(Motion.gentle, value: state.people.count)
        .accessibilityHint("打开一起听")
    }
}
