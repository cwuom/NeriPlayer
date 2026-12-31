import Foundation
import NeriCore

/// 同一份录音才相同的名字，不分音质，提前算好的结果按它存。认不出是哪一份时为空
nonisolated enum Recording {
    /// 换了平台或者来自房主的、只有一段试听的，和这首歌自己的录音不是一回事
    static func name(of song: Song, playing stream: ResolvedStream) -> String? {
        guard !stream.isPreview, !stream.isLive, stream.replacement == nil, stream.roomUrl == nil else { return nil }
        return song.isRemote ? song.key : name(of: song, at: URL(filePath: stream.url))
    }

    /// 本地的歌按文件本身来认，换了内容就不算同一份
    static func name(of song: Song, at file: URL) -> String? { song.isRemote ? song.key : SongSource.file(file).identity() }
}
