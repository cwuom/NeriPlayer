import CommonCrypto
import CryptoKit
import Foundation

/// 设置备份文件。登录信息只有加了密码才会写进去
nonisolated enum SettingsFile {
    struct Content {
        var settings: [String: Any]
        var logins: String?
    }

    enum Failure: Error { case unreadable, needsPassword, wrongPassword }

    static let minimumPassword = 8
    private static let type = "neriplayer.ios.settings"
    private static let rounds = 210_000

    static func write(_ content: Content, password: String?) throws -> Data {
        var payload: [String: Any] = ["settings": content.settings]
        var file: [String: Any] = ["type": type, "version": 1]
        guard let password else {
            file["content"] = payload
            return try JSONSerialization.data(withJSONObject: file, options: [.prettyPrinted, .sortedKeys])
        }
        payload["logins"] = content.logins
        let salt = SymmetricKey(size: .bits128).withUnsafeBytes { Data($0) }
        let sealed = try AES.GCM.seal(JSONSerialization.data(withJSONObject: payload), using: key(password, salt: salt, rounds: rounds), authenticating: Data(type.utf8))
        file["salt"] = salt.base64EncodedString()
        file["rounds"] = rounds
        file["sealed"] = sealed.combined!.base64EncodedString()
        return try JSONSerialization.data(withJSONObject: file, options: [.prettyPrinted, .sortedKeys])
    }

    static func read(_ data: Data, password: String?) throws -> Content {
        guard let file = try? JSONSerialization.jsonObject(with: data) as? [String: Any], file["type"] as? String == type else { throw Failure.unreadable }
        if let content = file["content"] as? [String: Any] { return try self.content(content) }
        guard let salt = (file["salt"] as? String).flatMap({ Data(base64Encoded: $0) }), let rounds = file["rounds"] as? Int, (1...10_000_000).contains(rounds),
              let sealed = (file["sealed"] as? String).flatMap({ Data(base64Encoded: $0) }), let box = try? AES.GCM.SealedBox(combined: sealed)
        else { throw Failure.unreadable }
        guard let password else { throw Failure.needsPassword }
        guard let opened = try? AES.GCM.open(box, using: key(password, salt: salt, rounds: rounds), authenticating: Data(type.utf8)),
              let payload = try? JSONSerialization.jsonObject(with: opened) as? [String: Any]
        else { throw Failure.wrongPassword }
        return try content(payload)
    }

    private static func content(_ payload: [String: Any]) throws -> Content {
        guard let settings = payload["settings"] as? [String: Any] else { throw Failure.unreadable }
        return Content(settings: settings, logins: payload["logins"] as? String)
    }

    /// 故意算得慢，让人没法一个个密码去试
    private static func key(_ password: String, salt: Data, rounds: Int) -> SymmetricKey {
        var derived = [UInt8](repeating: 0, count: 32)
        let secret = Array(password.utf8).map(CChar.init(bitPattern:)), salt = Array(salt)
        CCKeyDerivationPBKDF(CCPBKDFAlgorithm(kCCPBKDF2), secret, secret.count, salt, salt.count, CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), UInt32(rounds), &derived, derived.count)
        return SymmetricKey(data: derived)
    }
}
