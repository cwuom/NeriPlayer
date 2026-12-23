import Foundation
import NeriCore
import Security

/// 登录凭据只进钥匙串：不随备份转移到别的设备，锁屏后台播放时也能读。只记着服务名，哪条线程都能用
nonisolated final class KeychainVault: CredentialVault, @unchecked Sendable {
    private let service: String

    init(service: String = "moe.ouom.neriplayer.credentials") { self.service = service }

    func read(name: String) -> String? {
        var query = base(name)
        query[kSecReturnData] = true
        query[kSecMatchLimit] = kSecMatchLimitOne
        var result: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess, let data = result as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    func write(name: String, value: String?) {
        guard let value else {
            SecItemDelete(base(name) as CFDictionary)
            return
        }
        let update: [CFString: Any] = [kSecValueData: Data(value.utf8)]
        if SecItemUpdate(base(name) as CFDictionary, update as CFDictionary) == errSecItemNotFound {
            var item = base(name)
            item[kSecValueData] = Data(value.utf8)
            item[kSecAttrAccessible] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            SecItemAdd(item as CFDictionary, nil)
        }
    }

    func clear() {
        SecItemDelete([kSecClass: kSecClassGenericPassword, kSecAttrService: service] as [CFString: Any] as CFDictionary)
    }

    private func base(_ name: String) -> [CFString: Any] {
        [kSecClass: kSecClassGenericPassword, kSecAttrService: service, kSecAttrAccount: name]
    }
}
