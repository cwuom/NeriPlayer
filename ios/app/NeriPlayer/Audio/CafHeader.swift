import Foundation

/// 自己做的声音说给播放器听时的文件头，后面紧跟着没压缩过的采样，低位在前
nonisolated enum CafHeader {
    /// `layout` 是声道怎么排，见 `AudioChannelLayoutTag`，两个声道以内的不用写
    static func make(rate: Int, channels: Int, bits: Int, isFloat: Bool = false, layout: UInt32? = nil, bytes: Int) -> Data {
        var format = Data()
        format.append(big: Double(rate).bitPattern)
        format.append(contentsOf: "lpcm".utf8)
        // 1 是浮点，2 是低位在前
        for value in [isFloat ? 3 : 2, channels * bits / 8, 1, channels, bits] { format.append(big: UInt32(value)) }

        var header = Data("caff".utf8)
        header.append(big: UInt32(0x10000))
        header.append(chunk: "desc", format)
        if let layout {
            var order = Data()
            for value in [layout, 0, 0] { order.append(big: value) }
            header.append(chunk: "chan", order)
        }
        header.append(contentsOf: "data".utf8)
        header.append(big: Int64(bytes + 4))
        header.append(big: UInt32(0))
        return header
    }
}

private nonisolated extension Data {
    mutating func append<Value: FixedWidthInteger>(big value: Value) { Swift.withUnsafeBytes(of: value.bigEndian) { append(contentsOf: $0) } }

    mutating func append(chunk name: String, _ body: Data) {
        append(contentsOf: name.utf8)
        append(big: Int64(body.count))
        append(body)
    }
}
