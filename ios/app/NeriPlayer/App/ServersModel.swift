import NeriCore
import Observation
import SwiftUI

// 对外只有挂起函数和不可变的数据
extension ServerLibrary: @retroactive @unchecked Sendable {}
extension ServerLikes: @retroactive @unchecked Sendable {}
extension ServerChange: @retroactive @unchecked Sendable {}
extension ServerQueue: @retroactive @unchecked Sendable {}
extension ServerArtistAbout: @retroactive @unchecked Sendable {}

/// 对音乐服务器做的事：改歌单、分享、接着听别的设备的列表，以及喜欢的歌和服务器互相同步
@Observable
final class ServersModel {
    @ObservationIgnored weak var app: AppModel?
    private let core: ServerLibrary
    private let likes: ServerLikes
    @ObservationIgnored private var subscriptions: [NeriCore.Subscription] = []

    private(set) var likesStatus = ServerLikesStatus.idle
    /// 在这里改过几次，开着的页面跟着重新取
    private var edits: [String: Int] = [:]

    init(core: MusicCore) {
        (self.core, likes) = (core.servers, core.serverLikes)
        subscriptions = [
            core.servers.observeChanges { [weak self] change in MainActor.assumeIsolated { self?.changed(change) } },
            core.serverLikes.observe { [weak self] status in MainActor.assumeIsolated { self?.likesStatus = status } }
        ]
    }

    // MARK: 喜欢的歌和服务器互相同步

    func setSyncsLikes(_ isOn: Bool) { likes.setEnabled(on: isOn) }
    /// 导入和撤销时服务器会换来换去，先不照新的对
    func holdLikes(_ isOn: Bool) { likes.hold(on: isOn) }
    func refreshLikes() { Task { [likes] in try? await likes.refresh() } }

    // MARK: 哪些内容变了

    private func changed(_ change: ServerChange) {
        edits[(change.isPlaylists ? "playlists-" : "likes-") + change.serverId, default: 0] += 1
        if let key = change.playlistKey { edits[key, default: 0] += 1 }
    }

    func playlistEdits(on server: String) -> Int { edits["playlists-\(server)"] ?? 0 }
    func likeEdits(on server: String) -> Int { edits["likes-\(server)"] ?? 0 }

    /// 歌单里的歌、名字或公开与否变过几次
    func edits(of playlist: CollectionRef) -> Int {
        guard playlist.platform == .subsonic, playlist.kind == .playlist else { return 0 }
        return (edits[playlist.key] ?? 0) + playlistEdits(on: playlist.serverId)
    }

    // MARK: 歌单

    func create(_ name: String, with songs: [Song] = [], on server: String, done: @escaping () -> Void = {}) {
        app?.perform {
            try await self.core.createPlaylist(serverId: server, name: name, songs: songs)
            done()
            self.app?.show("已在服务器上新建「\(name)」")
        }
    }

    func add(_ songs: [Song], to playlist: CollectionRef, done: @escaping () -> Void = {}) {
        app?.perform {
            let added = try await self.core.addToPlaylist(ref: playlist, songs: songs)
            self.app?.show(added.intValue > 0 ? "已添加到「\(playlist.title)」" : "这些歌已经在「\(playlist.title)」里了")
            done()
        }
    }

    func remove(_ songs: [Song], from playlist: CollectionRef) async throws {
        _ = try await core.removeFromPlaylist(ref: playlist, songs: songs)
        app?.show("已移出 \(songs.count) 首")
    }

    func rename(_ playlist: CollectionRef, to name: String) {
        guard name != playlist.title else { return }
        edit { try await $0.renamePlaylist(ref: playlist, name: name) }
    }

    func setPublic(_ playlist: CollectionRef, _ isPublic: Bool) {
        edit { try await $0.setPlaylistPublic(ref: playlist, isPublic: isPublic) }
    }

    func delete(_ playlist: CollectionRef, then leave: @escaping () -> Void) {
        app?.perform {
            try await self.core.deletePlaylist(ref: playlist)
            leave()
            self.app?.show("已从服务器删除「\(playlist.title)」", symbol: "trash")
        }
    }

    private func edit(_ change: @escaping (ServerLibrary) async throws -> Void) {
        app?.perform {
            try await change(self.core)
            self.app?.show("已更新服务器歌单")
        }
    }

    // MARK: 相似的歌、链接

    func playSimilar(to song: Song) { similar { try await $0.similarSongs(song: song) } }
    func playSimilar(to collection: CollectionRef) { similar { try await $0.similarSongs(ref: collection) } }

    private func similar(_ find: @escaping (ServerLibrary) async throws -> [Song]) {
        let choice = app?.player.choose()
        app?.perform {
            let songs = try await find(self.core)
            guard choice == self.app?.player.latestChoice else { return }
            if songs.isEmpty { self.app?.show("服务器没有提供相似歌曲", symbol: "info.circle") } else { self.app?.player.play(songs) }
        }
    }

    func link(to song: Song) { link { try await $0.shareLink(song: song) } }
    func link(to collection: CollectionRef) { link { try await $0.shareLink(ref: collection) } }

    private func link(_ make: @escaping (ServerLibrary) async throws -> String) {
        app?.perform {
            let link = try await make(self.core)
            self.app?.mods.share(text: link)
        }
    }

    // MARK: 整台服务器

    func continueQueue(from server: String) {
        let choice = app?.player.choose()
        app?.perform {
            guard let queue = try await self.core.savedQueue(serverId: server), !queue.songs.isEmpty else {
                self.app?.show("服务器上还没有保存的播放列表", symbol: "info.circle")
                return
            }
            guard choice == self.app?.player.latestChoice else { return }
            self.app?.player.play(queue.songs, at: Int(queue.index), startMs: queue.positionMs)
            if !queue.savedBy.isEmpty { self.app?.show("接着放 \(queue.savedBy) 存下的列表", symbol: "play") }
        }
    }

    func saveQueue(to server: String) {
        guard let app else { return }
        let songs = app.player.queue, index = Int32(app.player.queueIndex), position = app.player.positionMs
        app.perform {
            let count = try await self.core.saveQueue(serverId: server, songs: songs, index: index, positionMs: position).intValue
            if count > 0 { app.show("已存到服务器，共 \(count) 首") } else { app.show("当前播放列表里没有这台服务器的歌曲", symbol: "info.circle") }
        }
    }

    func scan(_ server: String) {
        app?.perform {
            try await self.core.startScan(serverId: server)
            self.app?.show("服务器正在扫描，稍后刷新即可看到新歌曲", symbol: "magnifyingglass")
        }
    }
}

extension CollectionRef {
    /// 音乐服务器上的内容，编号的前半段是哪台服务器
    var serverId: String { platform == .subsonic ? String(id.prefix { $0 != "/" }) : "" }
}

extension Song {
    /// 来自哪台音乐服务器，电台也算
    var serverId: String? {
        guard platform == .subsonic else { return nil }
        let place = isStation ? id.drop { $0 != ":" }.dropFirst() : id[...]
        return String(place.prefix { $0 != "/" })
    }

    /// 没有封面时画什么
    var symbol: String { isStation ? "radio" : "music.note" }
}
