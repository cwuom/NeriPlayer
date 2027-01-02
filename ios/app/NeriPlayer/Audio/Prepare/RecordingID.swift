import Foundation
import NeriCore

/// 同一份录音才相同的名字，不分音质，提前算好的结果按它存。认不出是哪一份时为空
nonisolated enum RecordingID {
    /// 换了平台或者来自房主的、只有一段试听的，和这首歌自己的录音不是一回事
    static func name(of song: Song, playing stream: ResolvedStream) -> String? {
        guard !stream.isPreview, !stream.isLive, stream.replacement == nil, stream.roomUrl == nil else { return nil }
        return stream.isLocalFile ? name(of: song, at: URL(filePath: stream.url)) : song.key
    }

    /// 本地的歌按文件本身来认，换了内容就不算同一份。下载时换过来源的也一样。
    /// 不同目录里可以有文件名、大小和时间都一样的两份，所以带上是哪首歌
    static func name(of song: Song, at file: URL) -> String? {
        song.isRemote && !isReplaced(file) ? song.key : SongSource.file(file).identity().map { "\(song.key)|\($0)" }
    }

    private static let mark = "moe.ouom.neriplayer.replaced"

    /// 下载到的不是这首歌自己的录音。记在文件上，挪了位置、写了标签也跟着走
    static func markReplaced(_ file: URL) {
        _ = file.withUnsafeFileSystemRepresentation { path in path.map { setxattr($0, mark, "1", 1, 0, 0) } }
    }

    static func isReplaced(_ file: URL) -> Bool {
        file.withUnsafeFileSystemRepresentation { path in path.map { getxattr($0, mark, nil, 0, 0, 0) > 0 } } ?? false
    }
}
