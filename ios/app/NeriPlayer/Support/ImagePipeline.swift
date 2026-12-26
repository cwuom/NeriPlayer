import CryptoKit
import ImageIO
import NeriCore
import UIKit

/// 封面加载：按显示尺寸解码，内存里不留原图；同一张图同时只下载一次
actor ImagePipeline {
    static let shared = ImagePipeline()

    /// 把封面引用换成真实地址，由 AppModel 在启动时接上
    private var resolver: (@Sendable (String, Int) async -> URL?)?
    private var running: [String: Task<UIImage?, Never>] = [:]
    private nonisolated(unsafe) let memory: NSCache<NSString, UIImage> = {
        let cache = NSCache<NSString, UIImage>()
        cache.totalCostLimit = 40 << 20
        return cache
    }()
    private let covers = URLCache(memoryCapacity: 0, diskCapacity: 200 << 20, directory: URL.cachesDirectory.appending(path: "covers"))
    private lazy var session = NetworkRoutes.shared.session { [covers] in
        let configuration = URLSessionConfiguration.default
        NetworkRoute.prepare(configuration)
        ModMediaProtocol.prepare(configuration)
        configuration.urlCache = covers
        configuration.requestCachePolicy = .returnCacheDataElseLoad
        configuration.httpShouldSetCookies = false
        configuration.httpCookieStorage = nil
        configuration.timeoutIntervalForRequest = 15
        return URLSession(configuration: configuration, delegate: CoverMeter(), delegateQueue: nil)
    }

    func setResolver(_ resolver: @escaping @Sendable (String, Int) async -> URL?) {
        self.resolver = resolver
    }

    /// 已经在内存里时立刻返回，列表来回滚动不会闪一下
    nonisolated func cached(_ reference: String, pixels: Int) -> UIImage? {
        memory.object(forKey: Self.key(reference, pixels) as NSString)
    }

    /// 大图还没到时先拿来顶上的小图，多半是刚才列表里那张
    nonisolated func smaller(_ reference: String, than pixels: Int) -> UIImage? {
        let bucket = Self.bucket(pixels)
        return Self.buckets.last { $0 < bucket && cached(reference, pixels: $0) != nil }.flatMap { cached(reference, pixels: $0) }
    }

    func image(_ reference: String, pixels: Int) async -> UIImage? {
        let bucket = Self.bucket(pixels)
        let key = Self.key(reference, pixels)
        if let hit = memory.object(forKey: key as NSString) { return hit }
        if let task = running[key] { return await task.value }
        let task = Task { await load(reference, pixels: bucket, key: key) }
        running[key] = task
        let image = await task.value
        running[key] = nil
        return image
    }

    /// 看大图和存相册用的原图，不进内存缓存
    func original(_ reference: String) async -> UIImage? {
        guard let url = await resolver?(reference, 2160) else { return nil }
        if url.isFileURL { return UIImage(contentsOfFile: url.path) }
        return await fetch(url).flatMap(UIImage.init)
    }

    /// 写进音频文件用的图片内容，标签里只能放 JPEG 和 PNG，别的格式转一下
    func data(_ reference: String, pixels: Int) async -> Data? {
        guard let url = await resolver?(reference, pixels) else { return nil }
        let data = url.isFileURL ? try? Data(contentsOf: url) : await fetch(url)
        guard let data, data.count < 8 << 20 else { return nil }
        if data.starts(with: [0xff, 0xd8, 0xff]) || data.starts(with: [0x89, 0x50, 0x4e, 0x47]) { return data }
        return await Self.decode(data, pixels: pixels)?.jpegData(compressionQuality: 0.9)
    }

    func clearMemory() { memory.removeAllObjects() }

    var diskBytes: Int64 { Int64(covers.currentDiskUsage) }

    func clearDisk() { covers.removeAllCachedResponses() }

    private func fetch(_ url: URL) async -> Data? {
        let request = URLRequest(url: url)
        // 模组给的封面不是系统自己去取的，它不管存，也不计流量
        guard ModMediaProtocol.handles(url) else { return try? await session.current().data(for: request).0 }
        if let kept = covers.cachedResponse(for: request) { return kept.data }
        guard let (data, response) = try? await session.current().data(for: request), (response as? HTTPURLResponse)?.statusCode == 200 else { return nil }
        covers.storeCachedResponse(CachedURLResponse(response: response, data: data, storagePolicy: .allowed), for: request)
        TrafficMeter.shared.add(Int64(data.count), .cover)
        return data
    }

    private func load(_ reference: String, pixels: Int, key: String) async -> UIImage? {
        guard let url = await resolver?(reference, pixels) else { return nil }
        let data: Data?
        if url.isFileURL {
            data = try? Data(contentsOf: url, options: .mappedIfSafe)
        } else {
            data = await fetch(url)
        }
        guard let data, let image = await Self.decode(data, pixels: pixels) else { return nil }
        let cost = image.cgImage.map { $0.bytesPerRow * $0.height } ?? 0
        memory.setObject(image, forKey: key as NSString, cost: cost)
        return image
    }

    @concurrent
    static func decode(_ data: Data, pixels: Int) async -> UIImage? {
        let options: [CFString: Any] = [kCGImageSourceShouldCache: false]
        guard let source = CGImageSourceCreateWithData(data as CFData, options as CFDictionary) else { return nil }
        let thumbnail: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: pixels
        ]
        return CGImageSourceCreateThumbnailAtIndex(source, 0, thumbnail as CFDictionary).map { UIImage(cgImage: $0) }
    }

    /// 尺寸归到几档，同一张封面在列表和卡片里能共用
    private static let buckets = [160, 320, 640, 1080]
    private static func bucket(_ pixels: Int) -> Int { buckets.first { $0 >= pixels } ?? 1080 }

    private static func key(_ reference: String, _ pixels: Int) -> String {
        "\(bucket(pixels))|\(reference)"
    }
}

/// 只数真正从网上收的，缓存里读出来的不算
nonisolated private final class CoverMeter: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, didFinishCollecting metrics: URLSessionTaskMetrics) {
        let received = metrics.transactionMetrics.filter { $0.resourceFetchType == .networkLoad }.reduce(0) { $0 + $1.countOfResponseBodyBytesReceived }
        TrafficMeter.shared.add(received, .cover)
    }
}
