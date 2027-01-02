import SwiftUI
import UniformTypeIdentifiers

extension View {
    /// 从“文件”里挑一个文件，交给 `onPick` 的是系统拷进应用的一份，读完用 `PickedFile.discard` 删掉。
    /// `fileImporter` 给的是原文件的使用权。重新签过名、签名里的编号和包名对不上的应用拿不到它，
    /// 系统也不通知应用，看上去就是点了文件没有反应。让系统先拷一份就不需要这个使用权
    func filePicker(isPresented: Binding<Bool>, types: [UTType], onPick: @escaping (URL) -> Void) -> some View {
        copyPicker(isPresented: isPresented, types: types, allowsMany: false) { onPick($0[0]) }
    }

    /// 和 `filePicker` 一样，一次能选好几个。`types` 里有 `.folder` 时也能选文件夹，里面的东西会一起拷进来
    func filesPicker(isPresented: Binding<Bool>, types: [UTType], onPick: @escaping ([URL]) -> Void) -> some View {
        copyPicker(isPresented: isPresented, types: types, allowsMany: true, onPick: onPick)
    }

    private func copyPicker(isPresented: Binding<Bool>, types: [UTType], allowsMany: Bool, onPick: @escaping ([URL]) -> Void) -> some View {
        sheet(isPresented: isPresented) {
            FileCopyPicker(types: types, allowsMany: allowsMany) { urls in
                isPresented.wrappedValue = false
                if !urls.isEmpty { onPick(urls) }
            }
            .ignoresSafeArea()
        }
    }
}

nonisolated enum PickedFile {
    /// 第一次用到时先清掉以前没来得及删的，比如导入到一半应用被关掉
    private static let home: URL = {
        let folder = URL.temporaryDirectory.appending(path: "picked", directoryHint: .isDirectory)
        try? FileManager.default.removeItem(at: folder)
        return folder
    }()

    /// 系统总把同名的拷到同一个地方，后选的会换掉先选的。一次选的挪进一个单独的文件夹，还在排队没读到的就不受影响。
    /// 挪不动时照用原来那份
    static func claim(_ urls: [URL]) -> [URL] {
        let folder = home.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return urls.map { url in
            let own = folder.appending(path: url.lastPathComponent, directoryHint: url.hasDirectoryPath ? .isDirectory : .notDirectory)
            do { try FileManager.default.moveItem(at: url, to: own) } catch { return url }
            return own
        }
    }

    /// 只删临时目录里的那一份，文件夹连同里面的一起删，不会碰到用户自己的文件
    static func discard(_ url: URL) {
        let base = URL.temporaryDirectory.resolvingSymlinksInPath().path
        guard url.resolvingSymlinksInPath().path.hasPrefix(base.hasSuffix("/") ? base : base + "/") else { return }
        try? FileManager.default.removeItem(at: url)
        // 一起选的都删完了，装它们的文件夹也不留；里面还有东西时 rmdir 不会删
        let folder = url.deletingLastPathComponent()
        if folder.deletingLastPathComponent().path == home.path { rmdir(folder.path) }
    }

    /// 一次可能选了几百首，不能占着界面
    @concurrent
    static func discard(_ urls: [URL]) async { for url in urls { discard(url) } }
}

private struct FileCopyPicker: UIViewControllerRepresentable {
    let types: [UTType]
    let allowsMany: Bool
    /// 没有选就关掉时是空的
    let onFinish: ([URL]) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onFinish: onFinish) }

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: types, asCopy: true)
        picker.allowsMultipleSelection = allowsMany
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ controller: UIDocumentPickerViewController, context: Context) { context.coordinator.onFinish = onFinish }

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        var onFinish: ([URL]) -> Void

        init(onFinish: @escaping ([URL]) -> Void) { self.onFinish = onFinish }

        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) { onFinish(PickedFile.claim(urls)) }
        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) { onFinish([]) }
    }
}
