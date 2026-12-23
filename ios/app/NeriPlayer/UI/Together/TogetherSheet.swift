import NeriCore
import SwiftUI

/// 经过服务器的房间，和只在同一个 Wi-Fi 里的房间
enum TogetherGroup: String, CaseIterable {
    case cloud, lan

    var title: LocalizedStringKey { self == .cloud ? "云端" : "局域网" }
}

struct TogetherGroupPicker: View {
    @Binding var group: TogetherGroup

    var body: some View {
        Picker("一起听的方式", selection: $group) { ForEach(TogetherGroup.allCases, id: \.self) { Text($0.title).tag($0) } }
            .pickerStyle(.segmented)
            .labelsHidden()
            .listRowBackground(Color.clear)
            .listRowInsets(EdgeInsets())
    }
}

/// 一起听：没进房间时是开房间和加入，进了以后是房间本身
struct TogetherSheet: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @AppStorage("together.group") private var group = TogetherGroup.cloud

    var body: some View {
        NavigationStack {
            Form {
                Section { TogetherGroupPicker(group: $group) }
                if group == .lan {
                    LanSections()
                } else {
                    if let invite = app.together.invite { InviteCard(invite: invite) }
                    if let room = app.together.room { RoomSections(room: room) } else { LobbySections() }
                }
            }
            .animation(Motion.gentle, value: app.isListeningTogether)
            .navigationTitle("一起听")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("关闭", systemImage: "xmark") { dismiss() } }
                ToolbarItem(placement: .primaryAction) { NavigationLink { TogetherSettingsPage() } label: { Label("设置", systemImage: "gearshape") } }
            }
        }
        .overlay(alignment: .top) {
            if let toast = app.toast { ToastView(toast: toast).padding(.top, 52).transition(.move(edge: .top).combined(with: .opacity)) }
        }
        .presentationDetents([.fraction(0.72), .large])
        .presentationDragIndicator(.visible)
        .task { await app.together.loadProfile() }
        .onAppear(perform: showActive)
        .onChange(of: app.together.invite != nil) { _, _ in showActive() }
    }

    /// 已经在哪种房间里，打开就是哪一边
    private func showActive() {
        if app.together.isActive || app.together.invite != nil { group = .cloud } else if app.lan.isActive { group = .lan }
    }
}

/// 朋友发来的邀请，点了加入才会真的进去
private struct InviteCard: View {
    let invite: TogetherInvite
    @Environment(AppModel.self) private var app
    @Environment(\.onAccent) private var onAccent

    var body: some View {
        Section {
            VStack(spacing: 14) {
                MemberBadge(name: invite.inviter ?? "", color: 0, size: 60)
                VStack(spacing: 4) {
                    Group {
                        if let inviter = invite.inviter, !inviter.isEmpty { Text("\(inviter) 邀请你一起听") } else { Text("朋友邀请你一起听") }
                    }
                    .font(.title3.weight(.semibold))
                    .multilineTextAlignment(.center)
                    Text("房间 \(invite.roomId)").font(.subheadline.monospaced()).foregroundStyle(.secondary)
                    if let server = invite.server { Text("服务器 \(server)").font(.footnote).foregroundStyle(.secondary).lineLimit(1).truncationMode(.middle) }
                    if app.isListeningTogether { Text("加入后会离开现在的房间").font(.footnote).foregroundStyle(.secondary) }
                }
                HStack(spacing: 12) {
                    Button("不了") { withAnimation(Motion.gentle) { app.together.invite = nil } }.buttonStyle(.bordered)
                    Button { Task { await app.together.join(invite) } } label: {
                        WorkLabel(title: "加入房间", isWorking: app.together.work == .joining).foregroundStyle(onAccent)
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(app.together.work != nil)
                }
                .controlSize(.large)
                .buttonBorderShape(.capsule)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 10)
        } footer: { FailureNote(isShown: true) }
        .transition(.opacity)
    }
}

// MARK: 还没进房间

private struct LobbySections: View {
    @Environment(AppModel.self) private var app
    @Environment(\.onAccent) private var onAccent
    @State private var text = ""

    var body: some View {
        let together = app.together
        Section {
            VStack(spacing: 14) {
                HStack(spacing: 18) {
                    CoverImage(reference: app.player.song?.coverUrl, size: 64, cornerRadius: 12)
                    Image(systemName: "wave.3.right").font(.title2.weight(.semibold)).foregroundStyle(.tint).symbolEffect(.variableColor.iterative, isActive: together.work == .creating)
                    CoverImage(reference: app.player.song?.coverUrl, size: 64, cornerRadius: 12)
                }
                .accessibilityHidden(true)
                VStack(spacing: 4) {
                    Text("和朋友同时听一首歌").font(.title3.weight(.semibold))
                    Text("切歌、暂停和进度都保持一致，安卓上的朋友也能加入").font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                }
                Button { Task { await together.create() } } label: { WorkLabel(title: "开一个房间", isWorking: together.work == .creating).foregroundStyle(onAccent) }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.large)
                    .buttonBorderShape(.capsule)
                    .disabled(!app.player.hasSong || together.work != nil)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 10)
        } footer: {
            VStack(alignment: .leading, spacing: 6) {
                FailureNote(isShown: together.invite == nil)
                if app.lan.isActive { Text("开云端房间会先离开局域网房间") }
                if let song = app.player.song { Text("房间会从《\(song.title)》和现在的播放列表开始") } else { Text("先放一首歌，再开房间") }
            }
        }
        Section("加入朋友的房间") {
            HStack {
                TextField("邀请链接或整段邀请文字", text: $text)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .submitLabel(.join)
                    .onSubmit(read)
                if text.isEmpty {
                    PasteButton(payloadType: String.self) { texts in
                        let pasted = texts.first ?? ""
                        Task { @MainActor in together.read(pasted) }
                    }
                    .labelStyle(.titleOnly)
                    .buttonBorderShape(.capsule)
                } else {
                    Button("查看", action: read).buttonStyle(.bordered).buttonBorderShape(.capsule)
                }
            }
        }
        if let profile = together.profile {
            Section("朋友看到的名字") { NicknameField(saved: profile.nickname) }
        }
    }

    private func read() {
        app.together.read(text)
        if app.together.invite != nil { text = "" }
    }
}

// MARK: 房间里

private struct RoomSections: View {
    let room: TogetherState
    @Environment(AppModel.self) private var app
    @Environment(\.onAccent) private var onAccent
    @State private var confirmsLeaving = false

    var body: some View {
        let colors = MemberBadge.colors(for: room.members.map(\.id))
        Section {
            VStack(spacing: 14) {
                HStack(spacing: -14) {
                    ForEach(room.members.prefix(6), id: \.id) { member in
                        MemberBadge(name: member.name, color: colors[member.id] ?? 0, size: 60)
                            .overlay { Circle().strokeBorder(Color(uiColor: .secondarySystemGroupedBackground), lineWidth: 3) }
                            .transition(.scale(scale: 0.4).combined(with: .opacity))
                    }
                }
                .animation(Motion.gentle, value: room.members.map(\.id))
                .accessibilityHidden(true)
                VStack(spacing: 6) {
                    Text(verbatim: room.roomId ?? "").font(.system(.title, design: .rounded, weight: .bold)).kerning(3).textSelection(.enabled).accessibilityLabel("房间 \(room.roomId ?? "")")
                    ConnectionLine(room: room)
                }
                if let share = shareText {
                    HStack(spacing: 12) {
                        ShareLink(item: share) { Label("邀请朋友", systemImage: "person.badge.plus").fontWeight(.semibold).padding(.horizontal, 12).foregroundStyle(onAccent) }.buttonStyle(.borderedProminent)
                        Button("复制邀请信息", systemImage: "doc.on.doc") { copyText(share, app: app) }.labelStyle(.iconOnly).buttonStyle(.bordered)
                    }
                    .controlSize(.large)
                    .buttonBorderShape(.capsule)
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 10)
        } footer: { FailureNote(isShown: app.together.invite == nil) }
        Section("\(room.members.count) 人在听") {
            ForEach(room.members, id: \.id) { member in
                HStack(spacing: 12) {
                    MemberBadge(name: member.name, color: colors[member.id] ?? 0, size: 34)
                    Text(member.name)
                    if member.isMe { Text("我").font(.footnote).foregroundStyle(.secondary) }
                    Spacer()
                    if member.isHost { Label("房主", systemImage: "crown").font(.footnote).foregroundStyle(.secondary) }
                }
                .alignmentGuide(.listRowSeparatorLeading) { _ in 46 }
                .accessibilityElement(children: .combine)
            }
        }
        RulesSection(rules: room.rules, isEditable: room.isHost)
        Section {
            Button {
                Task { await app.together.refresh() }
            } label: {
                HStack {
                    Text("重新同步")
                    Spacer()
                    if app.together.work == .refreshing { ProgressView() }
                }
            }
            .disabled(app.together.work != nil)
            Button(room.isHost ? "结束一起听" : "离开房间", role: .destructive) {
                if room.isHost, room.members.count > 1 { confirmsLeaving = true } else { app.together.leave() }
            }
            .confirmationDialog("结束一起听？", isPresented: $confirmsLeaving, titleVisibility: .visible) {
                Button("结束", role: .destructive) { app.together.leave() }
            } message: { Text("你是房主，离开后房间会关闭，其他人也会退出") }
        }
    }

    private var shareText: String? {
        guard let link = room.inviteLink else { return nil }
        return String(localized: "\(room.myName) 邀请你在 NeriPlayer 中加入房间 \(room.roomId ?? "")。复制后打开 App 加入。") + "\n" + link
    }
}

private struct ConnectionLine: View {
    let room: TogetherState

    var body: some View {
        HStack(spacing: 7) {
            Circle().fill(color).frame(width: 8, height: 8).modifier(Pulse(isActive: room.connection == .connecting))
            Group {
                if room.connection == .connecting {
                    Text("正在连接…")
                } else if room.connection == .offline {
                    Text("连接断开，正在重连")
                } else if room.hostIsAway {
                    Text("房主掉线了，等待重连")
                } else if room.isHost {
                    Text("已连接，你是房主")
                } else if room.canControl {
                    Text("已连接，你也可以切歌")
                } else {
                    Text("已连接，由房主控制播放")
                }
            }
            .font(.subheadline)
            .foregroundStyle(.secondary)
            .contentTransition(.opacity)
        }
        .animation(Motion.gentle, value: room.connection)
    }

    private var color: Color { room.connection == .online ? (room.hostIsAway ? .orange : .green) : room.connection == .connecting ? .orange : .red }
}

struct Pulse: ViewModifier {
    let isActive: Bool

    func body(content: Content) -> some View { if isActive { content.modifier(Breathing()) } else { content } }
}

// MARK: 共用

/// 三条规则。房主随时能改，没进房间时改的是下次开房间用的
struct RulesSection: View {
    let rules: TogetherRules
    let isEditable: Bool
    @Environment(AppModel.self) private var app

    var body: some View {
        Section {
            row("允许听众操作", "听众也能切歌、暂停和拖动进度", isOn: rules.membersControl) { TogetherRules(membersControl: $0, pausesOnChange: rules.pausesOnChange, sharesLinks: rules.sharesLinks) }
            row("有人进出时暂停", "等人到齐了再接着听", isOn: rules.pausesOnChange) { TogetherRules(membersControl: rules.membersControl, pausesOnChange: $0, sharesLinks: rules.sharesLinks) }
            row("分享播放地址", "朋友没有权限的歌，用房主的地址播放", isOn: rules.sharesLinks) { TogetherRules(membersControl: rules.membersControl, pausesOnChange: rules.pausesOnChange, sharesLinks: $0) }
        } header: { Text("房间规则") } footer: { if !isEditable { Text("只有房主能修改") } }
    }

    private func row(_ title: LocalizedStringKey, _ note: LocalizedStringKey, isOn: Bool, change: @escaping (Bool) -> TogetherRules) -> some View {
        Toggle(isOn: .init(get: { isOn }, set: { value in Task { await app.together.change(change(value)) } })) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                Text(note).font(.footnote).foregroundStyle(.secondary)
            }
        }
        .disabled(!isEditable)
    }
}

/// 名字的第一个字加一块颜色
struct MemberBadge: View {
    let name: String
    let color: Int
    let size: CGFloat

    var body: some View {
        ZStack {
            Circle().fill(Color(hex: Self.palette[color % Self.palette.count]))
            if let first = name.first {
                Text(String(first).uppercased()).font(.system(size: size * 0.42, weight: .semibold, design: .rounded))
            } else {
                Image(systemName: "person.fill").font(.system(size: size * 0.4))
            }
        }
        .foregroundStyle(.white)
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }

    private static let palette: [UInt32] = [0x3B5BA5, 0xC2335A, 0xA85A12, 0x2B7D4F, 0x19768A, 0x7447B5]

    /// 同一个人颜色固定，和前面的人撞色时顺延到下一种
    static func colors(for ids: [String]) -> [String: Int] {
        var taken: Set<Int> = [], result: [String: Int] = [:]
        for id in ids {
            // 系统自带的哈希每次启动都不同
            var index = Int(id.unicodeScalars.reduce(UInt32(7)) { $0 &* 31 &+ $1.value } % UInt32(palette.count))
            if taken.count < palette.count { while taken.contains(index) { index = (index + 1) % palette.count } }
            taken.insert(index)
            result[id] = index
        }
        return result
    }
}

struct NicknameField: View {
    let saved: String
    @Environment(AppModel.self) private var app
    @State private var name = ""
    @State private var problem: LocalizedStringResource?
    @FocusState private var isFocused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            TextField("名字", text: $name).submitLabel(.done).focused($isFocused).autocorrectionDisabled()
            if let problem { Text(problem).font(.footnote).foregroundStyle(.red) }
        }
        .onAppear { name = saved }
        .onChange(of: saved) { _, value in if !isFocused { name = value } }
        .onChange(of: isFocused) { _, focused in
            guard !focused else { return }
            Task { problem = await app.together.rename(name) }
        }
    }
}

struct WorkLabel: View {
    let title: LocalizedStringKey
    let isWorking: Bool

    var body: some View {
        Text(title).fontWeight(.semibold).padding(.horizontal, 12).opacity(isWorking ? 0 : 1).overlay { if isWorking { ProgressView() } }
    }
}

private struct FailureNote: View {
    let isShown: Bool
    @Environment(AppModel.self) private var app

    var body: some View {
        if isShown, let failure = app.together.failure { Label { Text(failure) } icon: { Image(systemName: "exclamationmark.triangle") }.foregroundStyle(.red) }
    }
}
