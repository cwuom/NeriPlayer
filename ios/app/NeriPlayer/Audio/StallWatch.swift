import Foundation

/// 想放却没有声音时，每隔一会儿看一眼还有没有指望。
///
/// 后面的数据要不来时，系统播放器不报错，也不再来要，状态一直是“等缓冲”，只能自己看出来
nonisolated struct StallWatch {
    struct Patience {
        /// 多久看一眼。按看的次数算，应用被挂起的时间不算在内
        var tick = Duration.milliseconds(500)
        /// 播放器已经不来要数据了，再看几眼才算数。它偶尔会马上又来要
        var abandoned = 2
        /// 手里明明有声音却不放，先推它一把，再等这么久还不放才算卡死
        var ready = 16
        /// 什么动静都没有。比一次请求的超时长一点，让它先自己重试
        var nothing = 50
        /// 连接这么久没有送来东西就是断了。挂起的时间也算，所以要比请求的超时长
        var silence = Duration.seconds(21)
    }

    struct Signs {
        var token: Int64
        var position = 0.0
        /// 缓冲到第几秒
        var bufferedTo = 0.0
        /// 从正在放的地方往后连着缓冲了多少秒
        var ahead = 0.0
        /// 从网上一共收到多少字节
        var received: Int64 = 0
        var isReady = false
        /// 请求失败了，之后播放器再没来要过
        var isAbandoned = false

        fileprivate func isSame(as other: Signs) -> Bool {
            (token, position, bufferedTo, received) == (other.token, other.position, other.bufferedTo, other.received) && isReady == other.isReady
        }
    }

    enum Verdict {
        case waiting
        /// 网速跟不上时系统会一直攒着不放。攒够了就直接放
        case ready
        /// 后面的数据不会再来了
        case lost
        case stuck
    }

    /// 手里有这么多秒就可以先放着
    static let plenty = 10.0

    var patience = Patience()
    private var last: Signs?
    private var still = 0, abandoned = 0, ready = 0

    init(patience: Patience = Patience()) { self.patience = patience }

    mutating func look(_ signs: Signs) -> Verdict {
        if let last, last.token != signs.token { (still, abandoned, ready) = (0, 0, 0) }
        still = last?.isSame(as: signs) == true ? still + 1 : 0
        last = signs
        abandoned = signs.isAbandoned && signs.ahead < Self.plenty ? abandoned + 1 : 0
        ready = signs.ahead >= Self.plenty ? ready + 1 : 0
        if abandoned >= patience.abandoned { return .lost }
        if still >= patience.nothing || ready >= patience.ready * 2 { return .stuck }
        return ready == patience.ready ? .ready : .waiting
    }
}
