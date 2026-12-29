import NeriCore
import Testing
@testable import NeriPlayer

@MainActor struct CommentTests {
    private struct Refused: Error {}

    private func comment(_ id: String) -> SongComment {
        SongComment(id: id, userName: "听众", avatarUrl: nil, userLevel: 0, text: id, likes: 0, isLiked: false, replyCount: 0, timeMs: 0, quotedName: nil, quotedText: nil, previews: [], emotes: [], pictures: [])
    }

    private func page(_ ids: [String]) -> CommentPage {
        CommentPage(comments: ids.map(comment), total: Int64(ids.count), hasMore: false, cursor: nil, root: nil)
    }

    /// 发送期间换过排序或账号，新的一张里已经有这条，不能再加一遍，也不能再多算一条回复
    @Test func whatWasSentOnlyJoinsTheListItWasWrittenIn() async {
        let feed = CommentFeed(), first = page(["1"]), later = page(["3", "1"])
        await feed.restart { _, _ in first }
        let isShown = feed.insert(comment("2"), into: feed.turn)
        #expect(isShown && feed.comments.map(\.id) == ["2", "1"] && feed.total == 2)
        let before = feed.turn
        await feed.restart { _, _ in later }
        let isRepeated = feed.insert(comment("3"), into: before)
        feed.addReply(to: "1", in: before)
        #expect(!isRepeated && feed.comments.map(\.id) == ["3", "1"] && feed.total == 2 && feed.replied.isEmpty)
        feed.addReply(to: "1", in: feed.turn)
        #expect(feed.replied == ["1": 1])
    }

    /// 换了账号以后，前一个人没点成的那一下不能写到后一个人的赞上，也不能挡着后一个人点
    @Test func aLateLikeStaysWithTheAccountThatTappedIt() async {
        let likes = CommentLikes()
        var reports = 0
        let (answer, old) = AsyncStream.makeStream(of: Void.self), (reply, new) = AsyncStream.makeStream(of: Void.self)
        let first = likes.set("1", false) { for await _ in answer {}; throw Refused() } failed: { _ in reports += 1 }
        #expect(likes.marks == ["1": false] && likes.sending == ["1"])
        likes.restart()
        #expect(likes.marks.isEmpty && likes.sending.isEmpty)
        let second = likes.set("1", false) { for await _ in reply {} } failed: { _ in reports += 1 }
        old.finish()
        await first.value
        #expect(likes.marks == ["1": false] && likes.sending == ["1"])
        new.finish()
        await second.value
        #expect(likes.marks == ["1": false] && likes.sending.isEmpty && reports == 0)
        // 没换账号时照旧退回去，也要说一声
        await likes.set("1", true) { throw Refused() } failed: { _ in reports += 1 }.value
        #expect(likes.marks == ["1": false] && likes.sending.isEmpty && reports == 1)
    }
}
