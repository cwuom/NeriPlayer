import AVFoundation
import NeriCore
import UIKit

/// 局域网一起听在 iOS 上要用到的系统能力：出声、打开要分享的声音、备好封面和歌词
final class RoomPlatform: LanPlatform {
    private let bridge: PlaybackBridge
    private weak var local: LocalLibrary?
    /// 房主分享的就是听歌缓存里的那一份
    private let cache: StreamCache
    private let network: StreamNetwork
    private let roomCache = StreamCache(directory: URL.cachesDirectory.appending(path: "room", directoryHint: .isDirectory), limitBytes: 300 << 20)
    private let roomNetwork: StreamNetwork

    init(bridge: PlaybackBridge, cache: StreamCache, local: LocalLibrary) {
        (self.bridge, self.cache) = (bridge, cache)
        self.local = local
        network = StreamNetwork(queue: cache.queue)
        roomNetwork = StreamNetwork(queue: roomCache.queue, isLocal: true)
        forgetRoomSounds()
    }

    func createOutput(listener: any LanOutputListener) -> any LanOutput {
        RoomOutput(listener: listener, cache: roomCache, network: roomNetwork) { [bridge] in await bridge.claimSession() } onClosed: { [weak self] in self?.forgetRoomSounds() }
    }

    /// 别人的歌离开房间就不留了
    private func forgetRoomSounds() {
        Task { [roomCache] in
            // 播放器放手要一小会儿，还在用的文件删不掉
            try? await Task.sleep(for: .seconds(2))
            await roomCache.clear()
        }
    }

    func open(stream: ResolvedStream, onOpened: @escaping ((any LanAudioFile)?, String?) -> Void) {
        Task {
            do { onOpened(try await RoomAudioFile.open(stream, cache: cache, network: network), nil) } catch {
                AppLog.app.error("room audio failed to open: \(errorTrail(error), privacy: .public)")
                onOpened(nil, "SOURCE")
            }
        }
    }

    func cover(reference: String, pixels: Int32, onReady: @escaping (String?) -> Void) {
        Task {
            guard let image = await ImagePipeline.shared.image(reference, pixels: Int(pixels)) else { return onReady(nil) }
            onReady(await Self.write(image, within: CGFloat(pixels)))
        }
    }

    @concurrent
    private static func write(_ image: UIImage, within side: CGFloat) async -> String? {
        let size = CGSize(width: image.size.width * image.scale, height: image.size.height * image.scale)
        let ratio = min(1, side / max(size.width, size.height, 1))
        let target = CGSize(width: max(1, (size.width * ratio).rounded()), height: max(1, (size.height * ratio).rounded()))
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        format.preferredRange = .standard
        let data = UIGraphicsImageRenderer(size: target, format: format).pngData { _ in image.draw(in: CGRect(origin: .zero, size: target)) }
        let file = URL.temporaryDirectory.appending(path: "room-cover-\(UUID().uuidString).png")
        return (try? data.write(to: file)).map { file.path }
    }

    func lyrics(song: Song, onReady: @escaping (LyricTexts?) -> Void) {
        Task { onReady(await local?.lyrics(for: song)) }
    }
}
