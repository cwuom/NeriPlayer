import SwiftUI
import UniformTypeIdentifiers

extension View {
    /// 从“文件”里挑一个文件，交给 `onPick` 的是系统拷进应用的一份，读完用 `PickedFile.discard` 删掉。
    /// `fileImporter` 给的是原文件的使用权。重新签过名、签名里的编号和包名对不上的应用拿不到它，
    /// 系统也不通知应用，看上去就是点了文件没有反应。让系统先拷一份就不需要这个使用权
    func filePicker(isPresented: Binding<Bool>, types: [UTType], onPick: @escaping (URL) -> Void) -> some View {
        sheet(isPresented: isPresented) {
            FileCopyPicker(types: types) { url in
                isPresented.wrappedValue = false
                if let url { onPick(url) }
            }
            .ignoresSafeArea()
        }
    }
}

nonisolated enum PickedFile {
    /// 只删临时目录里的那一份，不会碰到用户自己的文件
    static func discard(_ url: URL) {
        let base = URL.temporaryDirectory.resolvingSymlinksInPath().path
        guard url.resolvingSymlinksInPath().path.hasPrefix(base.hasSuffix("/") ? base : base + "/") else { return }
        try? FileManager.default.removeItem(at: url)
    }
}

private struct FileCopyPicker: UIViewControllerRepresentable {
    let types: [UTType]
    /// 没有选就关掉时是空的
    let onFinish: (URL?) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onFinish: onFinish) }

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: types, asCopy: true)
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ controller: UIDocumentPickerViewController, context: Context) { context.coordinator.onFinish = onFinish }

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        var onFinish: (URL?) -> Void

        init(onFinish: @escaping (URL?) -> Void) { self.onFinish = onFinish }

        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) { onFinish(urls.first) }
        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) { onFinish(nil) }
    }
}
