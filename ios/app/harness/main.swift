// 在 Mac 上静音跑真正的播放引擎：swiftc 直接编译 Audio 目录，不需要模拟器
import AVFoundation
import Foundation

@MainActor
final class Probe: QueueEngineDelegate {
    private(set) var log: [String] = []
    private let started = Date()
    private func note(_ text: String) { log.append(String(format: "%.1f ", Date().timeIntervalSince(started)) + text) }
    var playing = false, ended: Int64?, advanced: Int64?, failed: String?
    var position: Int64 = 0, duration: Int64 = 0
    func engine(_ engine: QueueEngine, token: Int64, playing: Bool, buffering: Bool) { self.playing = playing; note("state \(token) playing=\(playing) buffering=\(buffering)") }
    func engine(_ engine: QueueEngine, token: Int64, position: Int64, duration: Int64) { self.position = position; self.duration = duration }
    func engine(_ engine: QueueEngine, didEnd token: Int64) { ended = token; note("ended \(token)") }
    func engine(_ engine: QueueEngine, didAdvanceTo token: Int64) { advanced = token; note("advanced \(token)") }
    func engine(_ engine: QueueEngine, didFail token: Int64, message: String, isNetwork: Bool) {
        failed = (isNetwork ? "network: " : "") + message
        note("failed \(token) \(isNetwork ? "network " : "")\(message.prefix(90))")
    }
}

func footprint() -> Double {
    var info = task_vm_info_data_t()
    var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<natural_t>.size)
    _ = withUnsafeMutablePointer(to: &info) { $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) { task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count) } }
    return Double(info.phys_footprint) / 1_048_576
}

@MainActor
func wait(_ seconds: Double, until done: () -> Bool = { false }) async {
    let end = Date().addingTimeInterval(seconds)
    while Date() < end, !done() { try? await Task.sleep(for: .milliseconds(50)) }
}

/// 参数：每行一条 JSON，{"key","url","headers","mime","ext"}
struct Input: Decodable { var key: String; var url: String; var headers: [String: String]?; var mime: String?; var ext: String }

@MainActor
func check(_ input: Input, token first: Int64, cache: StreamCache) async -> String {
    let engine = QueueEngine(cache: cache)
    engine.setMutedForTesting()
    let probe = Probe()
    engine.delegate = probe
    let source = StreamSource(key: input.key, url: URL(string: input.url)!, headers: input.headers ?? [:], mimeType: input.mime, fileExtension: input.ext)
    func seconds(_ date: Date) -> String { String(format: "%.2fs", Date().timeIntervalSince(date)) }
    var report = "== \(input.key)\n"
    let started = Date()
    engine.load(EngineTrack(token: first, location: .stream(source)), startMs: 0, autoplay: true)
    await wait(15) { probe.playing && probe.duration > 0 || probe.failed != nil }
    report += "   startup=\(seconds(started))"
    await wait(2)
    let early = engine.positionMs
    let target = max(0, probe.duration - 12_000)
    engine.seek(target)
    let seekAt = Date()
    await wait(12) { engine.positionMs > target + 200 && probe.playing || probe.failed != nil }
    report += " duration=\(probe.duration) after2s=\(early) seek=\(seconds(seekAt)) at=\(engine.positionMs - target)ms past target\n"
    // 接上同一首再放一遍，看能不能自动切过去
    engine.enqueueNext(EngineTrack(token: first + 1, location: .stream(source)))
    await wait(14) { probe.advanced != nil || probe.failed != nil }
    await wait(1)
    report += "   advanced=\(probe.advanced == first + 1) at=\(engine.positionMs)ms complete=\(cache.completeFile(key: input.key) != nil)"
    engine.seek(max(0, probe.duration - 1_500))
    await wait(6) { probe.ended != nil || probe.failed != nil }
    report += " ended=\(probe.ended == first + 1) failed=\(probe.failed.map { String($0.prefix(90)) } ?? "-")\n   \(probe.log.joined(separator: " | "))"
    engine.stop()
    return report
}

@MainActor
func run() async {
    let lines = (try! String(contentsOfFile: CommandLine.arguments[1], encoding: .utf8)).split(separator: "\n")
    let inputs = lines.map { try! JSONDecoder().decode(Input.self, from: Data($0.utf8)) }
    let cache = StreamCache(directory: URL(filePath: CommandLine.arguments[2]), limitBytes: 1 << 30)
    let checks = inputs.enumerated().map { index, input in
        Task { @MainActor in print(await check(input, token: Int64(index * 10 + 1), cache: cache)) }
    }
    for item in checks { await item.value }
    print("footprint \(String(format: "%.1f", footprint()))MB, cache \(await cache.usedBytes() >> 20)MB")
}

setvbuf(stdout, nil, _IOLBF, 0)
Task { @MainActor in
    await run()
    exit(0)
}
// 不能用 dispatchMain：它让主队列跑在别的线程上，AVFoundation 发通知时会等自己
RunLoop.main.run()
