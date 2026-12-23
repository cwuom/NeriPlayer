import Foundation
import NeriCore

/// 模组的效果链。每首歌的声音处理里各有一条，这里把同一份计划发给它们，再从正在响的那条读回状态。
///
/// 链的内存都在自己的队列上分配和释放，音频线程只取现成的，谁也不等谁。没有计划时什么都不建
nonisolated final class ChainRoom: @unchecked Sendable {
    struct Plan: Sendable {
        /// 每个环节占 `stride` 个数，第一个是种类
        var layout: [Float]
        /// 每个环节是哪个模组的
        var owners: [String]

        static let stride = Int(neri_chain_layout() >> 8 & 0xFF)

        fileprivate var shape: Shape { Shape(kinds: owners.indices.map { layout[$0 * Self.stride] }, owners: owners) }

        fileprivate func only(_ kept: Set<String>) -> Plan {
            let places = owners.indices.filter { kept.contains(owners[$0]) }
            return Plan(layout: places.flatMap { layout[$0 * Self.stride..<($0 + 1) * Self.stride] }, owners: places.map { owners[$0] })
        }
    }

    struct Status: Sendable {
        /// 空着表示正在起作用，其他的写法见 `AudioChainReason`
        var reason: String?
        var cpuPercent: Float = 0
        var reductionDb: Float = 0
        var heard: Set<String> = []
        /// 一起放不下，留在外面的
        var left: Set<String> = []
    }

    /// 环节的种类、顺序和属于谁都一样时，换参数不用重新建
    fileprivate struct Shape: Equatable {
        var kinds: [Float]
        var owners: [String]
    }

    private struct Load {
        var wanted: Shape
        var heard: Set<String>
    }

    private struct Guest {
        var latest: Load?
        /// 过渡的几十毫秒里旧的那条还在响
        var loads: [Int32: Load] = [:]
    }

    private let queue = DispatchQueue(label: "moe.ouom.neriplayer.chain", qos: .userInitiated)
    private var plan: Plan?
    private var guests: [OpaquePointer: Guest] = [:]
    private var ticket: Int32 = 0
    /// 太占处理器或者放不下的，换成别的形状以前不再试
    private var refused: Shape?

    /// 空表示不要效果链了，正在响的很快淡回原来的声音
    func publish(_ next: Plan?) {
        queue.async { [self] in
            noteOverload()
            plan = next
            if refused != next?.shape { refused = nil }
            guests.keys.forEach(load)
            // 换下来的要等过渡完才能放掉
            queue.asyncAfter(deadline: .now() + 1) { [self] in guests.keys.forEach(neri_chain_sweep) }
        }
    }

    /// 一首歌开始之前。返回时效果已经装好，第一块声音就有
    func join(_ chain: OpaquePointer, sampleRate: Double) {
        queue.sync {
            noteOverload()
            neri_chain_prepare(chain, sampleRate)
            guests[chain] = Guest()
            load(chain)
        }
    }

    /// 返回以后不会再碰它
    func leave(_ chain: OpaquePointer) {
        queue.sync {
            noteOverload()
            guests[chain] = nil
        }
    }

    func status() -> Status {
        queue.sync {
            guard let plan else { return Status(reason: "none") }
            noteOverload()
            if refused == plan.shape { return Status(reason: "overload") }
            let states = guests.map { (guest: $0.value, state: neri_chain_state($0.key)) }
            // 接好的下一首可能已经在处理了，看最近有声音的那一条
            guard let (guest, state) = states.max(by: { $0.state.heardAt < $1.state.heardAt }), state.heardAt > 0,
                  clock_gettime_nsec_np(CLOCK_UPTIME_RAW) < state.heardAt + 2_000_000_000 else { return Status(reason: "idle") }
            if state.isUnsupported { return Status(reason: "format") }
            guard let load = guest.loads[state.installed] else { return Status(reason: "starting") }
            return Status(cpuPercent: state.cpuPercent, reductionDb: state.reductionDb, heard: load.heard, left: Set(load.wanted.owners).subtracting(load.heard))
        }
    }

    // MARK: 只在队列上

    private func load(_ chain: OpaquePointer) {
        guard let plan, plan.shape != refused else {
            guard guests[chain]?.latest != nil else { return }
            neri_chain_remove(chain)
            guests[chain]?.latest = nil
            return
        }
        if let latest = guests[chain]?.latest, latest.wanted == plan.shape {
            let kept = plan.only(latest.heard)
            return neri_chain_tune(chain, kept.layout, Int32(kept.owners.count))
        }
        ticket = ticket == .max ? 1 : ticket + 1
        let heard = install(plan, in: chain)
        guard !heard.isEmpty else {
            refused = plan.shape
            return load(chain)
        }
        let load = Load(wanted: plan.shape, heard: heard)
        var loads = (guests[chain] ?? Guest()).loads.filter { ticket - $0.key < 4 }
        loads[ticket] = load
        guests[chain] = Guest(latest: load, loads: loads)
    }

    /// 一起放不下时按先后一个个加进来，放不下的留在外面，不连累别的模组
    private func install(_ plan: Plan, in chain: OpaquePointer) -> Set<String> {
        let everyone = Set(plan.owners)
        if neri_chain_replace(chain, plan.layout, Int32(plan.owners.count), ticket) { return everyone }
        guard everyone.count > 1 else { return [] }
        var kept: Set<String> = [], tried: Set<String> = []
        for owner in plan.owners where tried.insert(owner).inserted {
            let next = plan.only(kept.union([owner]))
            if neri_chain_replace(chain, next.layout, Int32(next.owners.count), ticket) { kept.insert(owner) }
        }
        return kept
    }

    /// 自己停下的那一份记下来，换到下一首歌也不再试
    private func noteOverload() {
        for (chain, guest) in guests {
            guard let load = guest.loads[neri_chain_state(chain).overloaded] else { continue }
            guests[chain]?.loads = [:]
            guests[chain]?.latest = nil
            if load.wanted == plan?.shape { refused = load.wanted }
        }
    }
}

/// 核心来问状态时不一定在主线程
nonisolated extension ChainRoom.Status {
    var core: ModChainState { ModChainState(reason: reason, cpuPercent: cpuPercent, reductionDb: reductionDb, heard: heard, left: left) }
}

nonisolated extension ChainRoom.Plan {
    init(_ chain: ModChain) {
        self.init(layout: (0..<chain.layout.size).map { chain.layout.get(index: $0) }, owners: chain.owners)
    }
}
