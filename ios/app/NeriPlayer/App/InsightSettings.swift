import BackgroundTasks
import Foundation
import NeriCore

/// 高潮和情绪的偏好，和安卓的几项一样
nonisolated struct InsightSettings: Codable, Equatable, Sendable {
    var marksChorus = true
    var findsMood = true
    /// 平台标注和本机分析都有结论时以本机为准，也不再向平台查询
    var prefersAnalysis = false
    /// 充电时顺便分析下载好的歌
    var analyzesDownloads = true

    var isOn: Bool { marksChorus || findsMood }
    var analyzesWhileCharging: Bool { isOn && analyzesDownloads }

    func apply(to insights: SongInsights) {
        insights.showsChorus = marksChorus
        insights.showsMood = findsMood
        insights.prefersAnalysis = prefersAnalysis
    }
}

/// 充电时顺便把下载好的歌听一遍，打开了自动预处理的话再多做几首，放的时候直接就有。什么时候跑由系统定，通常是夜里
enum InsightSchedule {
    private static let identifier = "moe.ouom.neriplayer.insight"

    /// 必须在启动完成之前登记
    static func register() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: identifier, using: .main) { task in
            MainActor.assumeIsolated { run(task) }
        }
    }

    static func plan(_ settings: AppSettings) {
        let prepares = settings.preparing.isAutomatic
        guard settings.insight.analyzesWhileCharging || prepares else { return BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: identifier) }
        let request = BGProcessingTaskRequest(identifier: identifier)
        request.requiresExternalPower = true
        // 预处理还没下载的歌要取一份最低音质
        request.requiresNetworkConnectivity = prepares
        request.earliestBeginDate = .now.addingTimeInterval(15 * 60)
        do { try BGTaskScheduler.shared.submit(request) } catch { AppLog.app.info("insight schedule: \(error.localizedDescription, privacy: .public)") }
    }

    private static func run(_ task: BGTask) {
        let app = AppModel.shared
        let work = Task {
            await app.start()
            // 可能只为自动预处理排的
            var isDone = app.settings.insight.analyzesWhileCharging ? await app.insights.analyzeDownloads() : true
            if isDone { isDone = await app.preparer.runAutomatically() }
            // 没做完的下次接着来，做完了也要排下一次，之后还会有新下载的
            plan(app.settings)
            task.setTaskCompleted(success: isDone)
        }
        task.expirationHandler = { work.cancel() }
    }
}
