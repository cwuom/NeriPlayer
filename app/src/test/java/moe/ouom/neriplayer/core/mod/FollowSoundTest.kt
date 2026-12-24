package moe.ouom.neriplayer.core.mod

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainPlan
import moe.ouom.neriplayer.data.model.playback.chain.AudioNode
import moe.ouom.neriplayer.data.model.playback.chain.AudioNodeKind
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FollowSoundTest {
    private fun chain(id: String) = AudioChainPlan(listOf(AudioNode.of(AudioNodeKind.DELAY, id, emptyMap())))

    /** 记不下来就先不出声。以后记得下来了，或者用户换了一条，再接着用 */
    @Test
    fun soundThatCannotBeWrittenDownWaits() = runTest(UnconfinedTestDispatcher()) {
        val first = chain("a")
        val second = chain("b")
        val chains = MutableStateFlow<AudioChainPlan?>(null)
        val published = ArrayList<AudioChainPlan?>()
        var full = false
        backgroundScope.launch { followSound(chains, { !full }, published::add) }
        chains.value = first
        assertEquals(listOf(null, first), published)

        full = true
        published.clear()
        chains.value = second
        advanceTimeBy(45_000)
        assertEquals("nothing is heard until it is known whose it is", listOf<AudioChainPlan?>(null, null), published)
        full = false
        advanceTimeBy(30_000)
        assertEquals(second, published.last())

        full = true
        chains.value = first
        published.clear()
        chains.value = null
        advanceTimeBy(90_000)
        assertEquals("turning it off needs no record", listOf<AudioChainPlan?>(null), published)
    }
}
