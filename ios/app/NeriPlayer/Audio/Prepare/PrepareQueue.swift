import Foundation

/// 排队等着预处理的歌，退出应用以后还在
nonisolated struct PrepareQueue {
    struct Task: Codable, Equatable {
        /// 核心写出来的整首歌
        var song: String
        /// 同一首歌只排一次
        var key: String
        var items: [PrepareItem]
    }

    private struct Position: Codable, Equatable {
        var next = 0
        /// 之前几批已经做完的，进度接着往上数
        var before = 0
        var failed = 0
        /// 没有 Wi-Fi 或者没有模型，跳过去的
        var deferred: [Int] = []
    }

    /// 对齐结果最多存这么多份，再多就会把前面刚算好的挤掉
    static let limit = 2_000

    private let folder: URL
    private var tasks: [Task] = []
    private var at = Position()

    private var list: URL { folder.appending(path: "songs.json") }
    private var place: URL { folder.appending(path: "position.json") }

    init(folder: URL) {
        self.folder = folder
        guard let saved: Saved = Self.read(folder.appending(path: "songs.json")) else { return }
        tasks = saved.tasks
        // 名单换过，位置却没来得及写的话，从头数，做过的会很快跳过去
        if let found: Marked = Self.read(place), found.list == saved.id, found.at.next <= tasks.count, found.at.deferred.allSatisfy(tasks.indices.contains) { at = found.at }
        id = saved.id
    }

    private struct Saved: Codable { var id: UUID; var tasks: [Task] }
    private struct Marked: Codable { var list: UUID; var at: Position }
    private var id = UUID()

    var total: Int { at.before + tasks.count }
    var finished: Int { at.before + at.next - at.deferred.count }
    var failed: Int { at.failed }
    var waiting: Int { at.deferred.count }
    /// 跳过去的是哪几首
    var deferred: [String] { at.deferred.map { tasks[$0].key } }
    var next: Task? { tasks.indices.contains(at.next) ? tasks[at.next] : nil }
    /// 排在 `next` 后面的那首
    var following: Task? { tasks.indices.contains(at.next + 1) ? tasks[at.next + 1] : nil }
    /// 再往后的几首，给人看名单用
    func upcoming(_ count: Int) -> ArraySlice<Task> { tasks.dropFirst(at.next + 1).prefix(count) }
    var isDone: Bool { next == nil && at.deferred.isEmpty }

    /// 接在没做完的后面；已经在排队的歌只补上新选的项目。返回 `added` 里有几首排上了，名单满了的不算
    @discardableResult
    mutating func add(_ added: [Task]) -> Int {
        let left = tasks.dropFirst(at.next) + at.deferred.map { tasks[$0] }
        var merged: [Task] = [], places: [String: Int] = [:]
        for task in Array(left) + added {
            if let place = places[task.key] {
                merged[place].items += task.items.filter { !merged[place].items.contains($0) }
            } else {
                places[task.key] = merged.count
                merged.append(task)
            }
        }
        at = left.isEmpty ? Position() : Position(before: finished, failed: at.failed)
        tasks = Array(merged.prefix(Self.limit))
        save()
        return Set(added.map(\.key)).intersection(tasks.map(\.key)).count
    }

    /// 可以再试了，把跳过去的重新排上。`ready` 不为空时只排这几首，别的接着等
    mutating func retryDeferred(only ready: Set<String>? = nil) {
        let waiting = at.deferred.filter { ready?.contains(tasks[$0].key) == false }, again = at.deferred.filter { !waiting.contains($0) }
        guard !again.isEmpty else { return }
        let list = waiting.map { tasks[$0] } + tasks.dropFirst(at.next) + again.map { tasks[$0] }
        // 接着等的挪到最前面，算是已经跳过去了
        at = Position(next: waiting.count, before: finished, failed: at.failed, deferred: Array(waiting.indices))
        tasks = list
        save()
    }

    mutating func finish(_ outcome: PrepareOutcome) {
        guard next != nil else { return }
        if outcome.isLater { at.deferred.append(at.next) }
        if outcome == .failed { at.failed += 1 }
        at.next += 1
        mark()
    }

    mutating func clear() {
        (tasks, at) = ([], Position())
        try? FileManager.default.removeItem(at: list)
        try? FileManager.default.removeItem(at: place)
    }

    private mutating func save() {
        id = UUID()
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        write(Saved(id: id, tasks: tasks), to: list)
        mark()
    }

    private func mark() { write(Marked(list: id, at: at), to: place) }

    private func write(_ value: some Encodable, to url: URL) { try? JSONEncoder().encode(value).write(to: url, options: .atomic) }

    private static func read<Value: Decodable>(_ url: URL) -> Value? { (try? Data(contentsOf: url)).flatMap { try? JSONDecoder().decode(Value.self, from: $0) } }
}

/// 排在后面的先算：几项里有一项要重来，整首就重来
nonisolated enum PrepareOutcome: Int, Sendable {
    case ready, failed, needsModel, needsNetwork

    /// 条件好了还要再来
    var isLater: Bool { self == .needsModel || self == .needsNetwork }
}
