import Foundation
import ObjectiveC
import Synchronization

/// 模组换掉的界面文字。系统在主包里查文字时先看这里有没有，没有再照旧。
///
/// 系统查文字的方法有好几个，各个版本用的不一样，都在 `Bundle` 上，参数的样子是一致的，所以按样子找。
/// 找不到时最多是文字没有换，不影响别的。没有模组改文字时什么都不装
nonisolated enum ReplacedTexts {
    private static let table = Mutex<[String: String]>([:])
    private static let saved = "mod.texts", savedBy = "mod.texts.by"

    static func restore(_ defaults: UserDefaults = .standard) {
        let last = remembered(defaults)
        if !last.isEmpty { apply(last) }
    }

    /// 存的是界面上的键，换个版本同一个键可能已经是另一处的字，所以只认这一版自己存的。别的版本存的等模组重新说
    static func remembered(_ defaults: UserDefaults, by app: String = AppVersion.installed) -> [String: String] {
        guard defaults.string(forKey: savedBy) == app else { return [:] }
        return defaults.dictionary(forKey: saved) as? [String: String] ?? [:]
    }

    static func remember(_ texts: [String: String], _ defaults: UserDefaults = .standard, by app: String = AppVersion.installed) {
        defaults.set(texts.isEmpty ? nil : texts, forKey: saved)
        defaults.set(texts.isEmpty ? nil : app, forKey: savedBy)
    }

    /// 在安全模式里停用了模组。这时应用多半还没有读过模组，但后台任务可能已经读过
    static func forget() {
        remember([:])
        table.withLock { $0 = [:] }
    }

    /// 返回有没有变化
    static func set(_ texts: [String: String], _ defaults: UserDefaults = .standard) -> Bool {
        guard table.withLock({ $0 != texts }) else { return false }
        remember(texts, defaults)
        apply(texts)
        return true
    }

    private static func apply(_ texts: [String: String]) {
        table.withLock { $0 = texts }
        _ = installed
    }

    static func marked(_ locale: Locale, _ changes: Int) -> Locale {
        Locale(identifier: locale.identifier + (locale.identifier.contains("@") ? ";" : "@") + "neri=\(changes)")
    }

    private static func replacement(_ bundle: AnyObject, _ key: NSString, isAttributed: Bool) -> AnyObject? {
        guard bundle === Bundle.main, let text = table.withLock({ $0[key as String] }) else { return nil }
        return isAttributed ? NSAttributedString(string: text) : text as NSString
    }

    private typealias Lookup = @convention(c) (AnyObject, Selector, NSString, AnyObject?, AnyObject?) -> AnyObject?
    private typealias LocalizedLookup = @convention(c) (AnyObject, Selector, NSString, AnyObject?, AnyObject?, AnyObject?) -> AnyObject?

    private static let installed: Void = {
        var count: UInt32 = 0
        guard let methods = class_copyMethodList(Bundle.self, &count) else { return }
        defer { free(methods) }
        for index in 0..<Int(count) {
            let method = methods[index], selector = method_getName(method), name = NSStringFromSelector(selector)
            let isAttributed = name.contains("ocalizedAttributedStringForKey:value:table:")
            guard isAttributed || name.contains("ocalizedStringForKey:value:table:"), returnsObject(method) else { continue }
            let old = method_getImplementation(method)
            // 前两个是对象自己和方法名，后面是键、默认值、表名，有的还带着语言
            switch Int(method_getNumberOfArguments(method)) {
            case 5:
                let own = unsafeBitCast(old, to: Lookup.self)
                let new: @convention(block) (AnyObject, NSString, AnyObject?, AnyObject?) -> AnyObject? = { bundle, key, value, table in
                    replacement(bundle, key, isAttributed: isAttributed) ?? own(bundle, selector, key, value, table)
                }
                method_setImplementation(method, imp_implementationWithBlock(new))
            case 6 where takesObject(method, at: 5):
                let own = unsafeBitCast(old, to: LocalizedLookup.self)
                let new: @convention(block) (AnyObject, NSString, AnyObject?, AnyObject?, AnyObject?) -> AnyObject? = { bundle, key, value, table, language in
                    replacement(bundle, key, isAttributed: isAttributed) ?? own(bundle, selector, key, value, table, language)
                }
                method_setImplementation(method, imp_implementationWithBlock(new))
            default: continue
            }
        }
    }()

    private static func returnsObject(_ method: Method) -> Bool {
        let type = method_copyReturnType(method)
        defer { free(type) }
        return type.pointee == objectType
    }

    private static func takesObject(_ method: Method, at index: UInt32) -> Bool {
        guard let type = method_copyArgumentType(method, index) else { return false }
        defer { free(type) }
        return type.pointee == objectType
    }

    private static let objectType = CChar(UInt8(ascii: "@"))
}
