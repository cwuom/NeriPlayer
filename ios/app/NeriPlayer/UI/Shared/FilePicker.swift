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
    /// 只删临时目录里的那一份，文件夹连同里面的一起删，不会碰到用户自己的文件
    static func discard(_ url: URL) {
        let base = URL.temporaryDirectory.resolvingSymlinksInPath().path
        guard url.resolvingSymlinksInPath().path.hasPrefix(base.hasSuffix("/") ? base : base + "/") else { return }
        try? FileManager.default.removeItem(at: url)
    }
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

        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) { onFinish(urls) }
        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) { onFinish([]) }
    }
}
