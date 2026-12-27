import AVFoundation

/// 编码器会在每首歌的开头加一小段空白。文件写明了有多长时，大家都会裁掉它。
///
/// AAC 没写明时，苹果按惯例照样裁掉 2112 个采样，安卓一点不裁，说的是同一个“第几秒”，听到的却差 48 毫秒，
/// HE-AAC 差 96 毫秒。B 站和 YouTube 给的都没写明。这里算出系统自己猜着裁了多少，一起听时要还回去
nonisolated enum GuessedTrim {
    private static let aac: Set<AudioFormatID> = [kAudioFormatMPEG4AAC, kAudioFormatMPEG4AAC_HE, kAudioFormatMPEG4AAC_HE_V2]

    /// `isStated` 说文件有没有写明，只有 AAC 才会去问。看不出来就当写明了，宁可不动
    static func length(in asset: AVAsset, isStated: @Sendable () -> Bool?) async -> CMTime {
        guard let track = try? await asset.loadTracks(withMediaType: .audio).first,
              let (segments, formats) = try? await track.load(.segments, .formatDescriptions),
              let start = segments.first?.timeMapping.source.start, start.isNumeric, start > .zero,
              let format = formats.first, aac.contains(format.mediaSubType.rawValue), isStated() == false else { return .zero }
        return start
    }
}
