import Foundation
import Security

/// 应用写、小组件读的几份小文件。平时放在两边共用的文件夹里；
/// 有的签名没有这项权限（比如用免费的苹果账号自己签），就放进两边都能读的钥匙串，不然小组件一直是空的
nonisolated enum SharedFiles {
    enum Name: String, CaseIterable {
        case song = "now-playing.json"
        case cover = "cover.jpg"
        /// 灵动岛用的，图片大过它显示的尺寸系统会画成灰块
        case smallCover = "cover-small.jpg"
        case backdrop = "backdrop.png"
    }

    private static let group = "group.moe.ouom.neriplayer"

    /// AltStore 这类工具签名时会给共用文件夹改名，新名字写在 ALTAppGroups 里
    private static let folder: URL? = {
        let renamed = Bundle.main.object(forInfoDictionaryKey: "ALTAppGroups") as? [String] ?? []
        return ([group] + renamed).lazy.compactMap { FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: $0) }.first
    }()
    private static let drawer = folder == nil ? SharedDrawer.find() : nil

    /// 数据放在哪里，写进日志，小组件不显示时一看就知道
    static var place: String { folder != nil ? "folder" : drawer != nil ? "keychain" : "nowhere" }
    static var isUsable: Bool { folder != nil || drawer != nil }

    static func read(_ name: Name) -> Data? {
        if let folder { return try? Data(contentsOf: folder.appending(path: name.rawValue)) }
        return drawer?.read(name.rawValue)
    }

    /// 传空就删掉。返回写成了没有
    @discardableResult
    static func write(_ data: Data?, to name: Name) -> Bool {
        guard let folder else { return drawer?.write(data, to: name.rawValue) ?? false }
        let file = folder.appending(path: name.rawValue)
        guard let data else {
            try? FileManager.default.removeItem(at: file)
            return !FileManager.default.fileExists(atPath: file.path)
        }
        return (try? data.write(to: file, options: .atomic)) != nil
    }
}

/// 钥匙串里应用和小组件共用的一格。和登录信息不在一起，小组件碰不到那些
nonisolated struct SharedDrawer {
    var service = "moe.ouom.neriplayer.shared"
    /// 空着就放在自己的那一格，只有测试这么用
    let group: String?

    /// 这份签名不让共用时返回空
    static func find() -> SharedDrawer? {
        // 组名前面要带签名用的团队编号，加一条再读回来才知道是哪个
        let probe: [CFString: Any] = [kSecClass: kSecClassGenericPassword, kSecAttrService: "moe.ouom.neriplayer.team", kSecAttrAccount: "team"]
        var query = probe, result: CFTypeRef?
        query[kSecReturnAttributes] = true
        if SecItemCopyMatching(query as CFDictionary, &result) != errSecSuccess {
            query[kSecAttrAccessible] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            query[kSecValueData] = Data()
            guard SecItemAdd(query as CFDictionary, &result) == errSecSuccess else { return nil }
        }
        guard let own = (result as? [CFString: Any])?[kSecAttrAccessGroup] as? String, let team = own.split(separator: ".").first else { return nil }
        let drawer = SharedDrawer(group: "\(team).moe.ouom.neriplayer.shared")
        return drawer.isAllowed ? drawer : nil
    }

    private var isAllowed: Bool {
        let status = SecItemCopyMatching(item("now-playing.json") as CFDictionary, nil)
        return status == errSecSuccess || status == errSecItemNotFound
    }

    func read(_ name: String) -> Data? {
        var query = item(name), result: CFTypeRef?
        query[kSecReturnData] = true
        return SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess ? result as? Data : nil
    }

    @discardableResult
    func write(_ data: Data?, to name: String) -> Bool {
        guard let data else { return [errSecSuccess, errSecItemNotFound].contains(SecItemDelete(item(name) as CFDictionary)) }
        let updated = SecItemUpdate(item(name) as CFDictionary, [kSecValueData: data] as [CFString: Any] as CFDictionary)
        guard updated == errSecItemNotFound else { return updated == errSecSuccess }
        var new = item(name)
        new[kSecValueData] = data
        // 锁屏以后小组件也要能读
        new[kSecAttrAccessible] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        return SecItemAdd(new as CFDictionary, nil) == errSecSuccess
    }

    private func item(_ name: String) -> [CFString: Any] {
        var item: [CFString: Any] = [kSecClass: kSecClassGenericPassword, kSecAttrService: service, kSecAttrAccount: name]
        if let group { item[kSecAttrAccessGroup] = group }
        return item
    }
}
