import SwiftUI

/// 下载一个模型：大小、进度、取消和出错以后怎么办。人声分离和歌词对齐都用它
struct ModelDownload<Model: Sendable>: View {
    let installer: ModelInstaller<Model>
    /// 准备要多久，给个心理预期
    let preparing: LocalizedStringKey
    let tooSlow: LocalizedStringKey
    @Environment(AppModel.self) private var app
    @State private var confirmsCellular = false

    private var size: String { installer.downloadBytes.formatted(.byteCount(style: .file)) }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            switch installer.state {
            case .downloading(let received, let total):
                ProgressView(value: Double(received), total: Double(max(total, 1)))
                HStack {
                    Text(verbatim: "\(received.formatted(.byteCount(style: .file))) / \(total.formatted(.byteCount(style: .file)))").font(.footnote.monospacedDigit()).foregroundStyle(.secondary)
                    Spacer()
                    Button("取消") { installer.cancel() }.font(.footnote).buttonStyle(.borderless)
                }
            case .preparing:
                HStack(spacing: 10) {
                    ProgressView()
                    Text(preparing).font(.footnote).foregroundStyle(.secondary)
                }
            case .ready: EmptyView()
            case .none, .failed:
                if case .failed(let failure) = installer.state { Label(text(failure), systemImage: "exclamationmark.triangle").font(.footnote).foregroundStyle(.orange) }
                if installer.state != .failed(.tooSlow) {
                    Button { if app.isOnCellular, !installer.isDownloaded { confirmsCellular = true } else { installer.install() } } label: {
                        (installer.isDownloaded ? Text("重试") : Text("下载（\(size)）")).fontWeight(.semibold).frame(maxWidth: .infinity, minHeight: 30)
                    }
                    .buttonStyle(.borderedProminent)
                    .buttonBorderShape(.capsule)
                        .confirmationDialog("现在用的是移动网络，要下载 \(size) 吗？", isPresented: $confirmsCellular, titleVisibility: .visible) {
                            Button("开始下载") { installer.install() }
                        }
                }
            }
        }
        .animation(Motion.gentle, value: installer.state)
    }

    private func text(_ failure: ModelInstallFailure) -> LocalizedStringKey {
        switch failure {
        case .network: "连不上 GitHub。请检查网络或代理后重试"
        case .damaged: "下载到的文件不完整或已损坏，请重新下载"
        case .storage: "存储空间不足或文件写入失败，请清理空间后重试"
        case .tooSlow: tooSlow
        case .setup: "模型已经下好，但没能装上，请再试一次"
        }
    }
}
