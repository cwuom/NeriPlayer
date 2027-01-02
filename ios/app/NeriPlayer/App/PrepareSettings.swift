import Foundation

/// 能提前替歌曲做好的事
nonisolated enum PrepareItem: String, Codable, CaseIterable, Identifiable, Sendable {
    /// 情绪和高潮
    case mood
    case lyrics
    case spatial

    var id: Self { self }
}

/// 预处理的偏好，和安卓的几项一样
nonisolated struct PrepareSettings: Codable, Equatable, Sendable {
    /// 戴着耳机时用空间音频放。没预处理过的歌边放边算
    var spreadsSound = false
    /// 空间音频由应用自己渲染，给系统没有空间音频的耳机用。平时铺成六声道交给系统，能跟着头转
    var rendersInApp = false
    /// 空间音频的个人设置，没单独调过的耳机用它
    var taste = SpatialTaste()
    /// 每副耳机自己的那一套，键是 `EarRoute.key`
    var ownTastes: [String: SpatialTaste] = [:]
    /// 充电并且连着 Wi-Fi 时自动预处理我喜欢的和最近听的
    var isAutomatic = false
    /// 上次手动预处理选了哪些
    var chosen = PrepareItem.allCases

    func taste(for headphones: String?) -> SpatialTaste { headphones.flatMap { ownTastes[$0] } ?? taste }

    /// 没接耳机时改的是大家共用的那套
    mutating func set(_ taste: SpatialTaste, for headphones: String?) {
        if let headphones { ownTastes[headphones] = taste } else { self.taste = taste }
    }

    /// 头只有一个，每副耳机的那套都一起改
    mutating func set(head: Float) {
        taste.head = head
        for key in ownTastes.keys { ownTastes[key]?.head = head }
    }

    /// 戴着耳机时空间音频由谁渲染，两边不能一起来。系统的没开时，六声道会被它折回两个，不如放原来的
    func renderer(hasHeadphones: Bool, isSystemOn: Bool) -> SpatialRenderer {
        guard spreadsSound, hasHeadphones else { return .none }
        if rendersInApp { return .app }
        return isSystemOn ? .system : .none
    }
}

nonisolated enum SpatialRenderer: Equatable, Sendable { case none, app, system }
