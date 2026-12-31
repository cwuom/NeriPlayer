import NeriCore
import Photos
import SwiftUI

struct PictureRequest: Identifiable {
    let id = UUID()
    let references: [String]
    var index = 0
    /// 这张图是哪首歌的封面，本机的歌能从文件里拿到更清楚的
    var song: Song?
}

extension PictureRequest {
    init?(coverOf song: Song?) {
        guard let song, let cover = song.coverUrl else { return nil }
        self.init(references: [cover], song: song)
    }
}

/// 全屏看图：双指缩放、双击放大、下滑关闭、存到相册
struct PictureViewer: View {
    let request: PictureRequest
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var index: Int
    @State private var drag: CGFloat = 0
    @State private var isZoomed = false
    /// 只在这一页留着，不进图片缓存，列表占的内存不变
    @State private var embedded: UIImage?

    init(request: PictureRequest) {
        self.request = request
        _index = State(initialValue: request.index)
    }

    var body: some View {
        let progress = min(1, abs(drag) / 300)
        TabView(selection: $index) {
            ForEach(Array(request.references.enumerated()), id: \.offset) { item in ZoomablePicture(reference: item.element, sharper: embedded, isZoomed: $isZoomed).tag(item.offset) }
        }
        .tabViewStyle(.page(indexDisplayMode: request.references.count > 1 ? .automatic : .never))
        .offset(y: drag)
        .background { Color.black.opacity(1 - progress * 0.7).ignoresSafeArea() }
        .ignoresSafeArea()
        .simultaneousGesture(
            DragGesture(minimumDistance: 24)
                .onChanged { value in if abs(value.translation.height) > abs(value.translation.width) * 1.4 { drag = value.translation.height } }
                .onEnded { value in
                    if abs(drag) > 120 { dismiss() } else { withAnimation(Motion.snappy) { drag = 0 } }
                },
            // 放大以后上下拖是在看细节，不是要关掉
            isEnabled: !isZoomed
        )
        .onChange(of: index) { isZoomed = false }
        .task { if let song = request.song { embedded = await app.local.embeddedCover(of: song) } }
        .overlay(alignment: .topTrailing) {
            HStack(spacing: 10) {
                button("square.and.arrow.down", "存到相册") { save() }
                button("xmark", "关闭") { dismiss() }
            }
            .padding(16)
            .opacity(1 - progress)
        }
        .presentationBackground(.clear)
        .statusBarHidden()
    }

    private func button(_ symbol: String, _ label: LocalizedStringKey, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol).font(.system(size: 16, weight: .semibold)).foregroundStyle(.white).frame(width: 42, height: 42)
        }
        .glassSurface(in: Circle())
        .buttonStyle(.pressable)
        .accessibilityLabel(label)
    }

    private func save() {
        let reference = request.references[index]
        Task {
            var found = embedded
            if found == nil { found = await ImagePipeline.shared.original(reference) }
            guard let image = found else { return app.show("图片没有下载下来", symbol: "photo") }
            do {
                try await PHPhotoLibrary.shared().performChanges { @Sendable in PHAssetCreationRequest.creationRequestForAsset(from: image) }
                app.show("已存到相册", symbol: "photo")
            } catch {
                app.show("没有存到相册的权限，可以在系统设置里打开", symbol: "photo")
            }
        }
    }
}

struct ZoomablePicture: View {
    let reference: String
    var sharper: UIImage?
    @Binding var isZoomed: Bool
    @State private var picture = Fetched<UIImage>()
    @State private var scale: CGFloat = 1
    @State private var settled: CGFloat = 1
    @State private var offset = CGSize.zero
    @State private var settledOffset = CGSize.zero

    private var image: UIImage? { sharper ?? picture.value(for: reference, ready: { ImagePipeline.shared.cached($0, pixels: 1080) }, fetch: { await ImagePipeline.shared.original($0) }) }

    var body: some View {
        GeometryReader { proxy in
            Group {
                if sharper == nil, picture.hasFailed(reference) {
                    VStack(spacing: 16) {
                        Text("图片没有下载下来").foregroundStyle(.white.opacity(0.8))
                        Button("重试", systemImage: "arrow.clockwise") { picture.retry() }.buttonStyle(.bordered).buttonBorderShape(.capsule).tint(.white)
                    }
                } else if let image = image {
                    Image(uiImage: image).resizable().aspectRatio(contentMode: .fit)
                } else {
                    ProgressView().tint(.white)
                }
            }
            .frame(width: proxy.size.width, height: proxy.size.height)
            .scaleEffect(scale)
            .offset(offset)
            .gesture(
                MagnifyGesture()
                    .onChanged { scale = min(5, max(0.8, settled * $0.magnification)) }
                    .onEnded { _ in settle(scale < 1.05 ? 1 : scale, in: proxy.size) }
            )
            .simultaneousGesture(
                DragGesture().onChanged { value in
                    guard scale > 1 else { return }
                    offset = CGSize(width: settledOffset.width + value.translation.width, height: settledOffset.height + value.translation.height)
                }.onEnded { _ in settle(scale, in: proxy.size) },
                isEnabled: scale > 1
            )
            .onTapGesture(count: 2) { settle(scale > 1 ? 1 : 2.4, in: proxy.size) }
            // 横过来以后能拖的范围变了。没放大的那几张别动，它们会把外面的“正在放大”关掉
            .onChange(of: proxy.size) { _, room in if scale > 1 { settle(scale, in: room) } }
        }
    }

    /// 松手后图片不能离开屏幕：比屏幕大的那一边最多拖到边缘，小的那一边居中
    private func settle(_ value: CGFloat, in room: CGSize) {
        withAnimation(Motion.snappy) {
            scale = value
            offset = Self.bounded(offset, image: image?.size ?? room, scale: value, in: room)
        }
        settled = value
        settledOffset = offset
        isZoomed = value > 1
    }

    static func bounded(_ offset: CGSize, image: CGSize, scale: CGFloat, in room: CGSize) -> CGSize {
        guard scale > 1, image.width > 0, image.height > 0 else { return .zero }
        let fit = min(room.width / image.width, room.height / image.height) * scale
        let spare = CGSize(width: max(0, image.width * fit - room.width) / 2, height: max(0, image.height * fit - room.height) / 2)
        return CGSize(width: min(spare.width, max(-spare.width, offset.width)), height: min(spare.height, max(-spare.height, offset.height)))
    }
}
