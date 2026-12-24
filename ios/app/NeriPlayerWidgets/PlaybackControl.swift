import AppIntents
import SwiftUI
import WidgetKit

/// 控制中心、锁屏角上和操作按钮里的播放开关
struct PlaybackControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: NowPlayingSnapshot.controlKind, provider: Provider()) { isPlaying in
            ControlWidgetToggle("NeriPlayer", isOn: isPlaying, action: SetPlayingIntent()) { isOn in
                Label(isOn ? "正在播放" : "已暂停", systemImage: isOn ? "pause.fill" : "play.fill")
            }
        }
        .displayName("播放或暂停")
        .description("不打开应用就能接着听")
    }

    nonisolated private struct Provider: ControlValueProvider {
        let previewValue = false
        func currentValue() async throws -> Bool { NowPlayingSnapshot.load()?.isPlaying ?? false }
    }
}
