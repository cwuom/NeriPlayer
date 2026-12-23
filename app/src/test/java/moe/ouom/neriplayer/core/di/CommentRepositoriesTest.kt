package moe.ouom.neriplayer.core.di

import moe.ouom.neriplayer.data.model.comments.CommentPlatform
import org.junit.Assert.assertEquals
import org.junit.Test

class CommentRepositoriesTest {
    /** 模组的那个要先有应用的 Context，这里只看内置平台 */
    @Test
    fun builtInPlatformsAnswerForThemselves() {
        for (platform in listOf(CommentPlatform.NETEASE, CommentPlatform.BILIBILI)) {
            assertEquals(platform, AppContainer.commentRepositoryFor(platform).platform)
        }
    }
}
