package moe.ouom.neriplayer.ui.car.drive

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollectionContent
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollectionSource
import moe.ouom.neriplayer.ui.bigscreen.collection.CollectionStart as CarStart
import moe.ouom.neriplayer.ui.bigscreen.collection.rememberCollectionStart as rememberCarStart
import moe.ouom.neriplayer.ui.bigscreen.component.BigMore
import moe.ouom.neriplayer.ui.car.carSong
import moe.ouom.neriplayer.ui.i18n.UiText
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 一次只给一页的歌单，要等后面的页也取来再放 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class CarDrivePagingTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var songs by mutableStateOf(emptyList<Long>())
    private var loading by mutableStateOf(true)
    private var error by mutableStateOf<UiText?>(null)
    /** 播客和模组取后面的页时说整个歌单还在加载，也给得出一共有多少首；别的平台只说后面还有 */
    private var wholeListLoads by mutableStateOf(false)
    private var pages = 3
    private var requests = 0
    private var start: CarStart? = null

    /** 每一种结果出现时手里有几首歌 */
    private val seen = mutableListOf<Pair<CarStart, Int>>()

    @Before
    fun show() = rule.setContent {
        val shown = songs.map { carSong(it) }
        val source = BigCollectionSource(
            if (wholeListLoads) BigCollectionContent(shown, loading = loading, total = pages * PageSize) else BigCollectionContent(shown),
            more = BigMore(available = songs.size < pages * PageSize, loading = loading, load = { requests++; loading = true }, error = error)
        )
        start = rememberCarStart("list", source).also { seen += it to songs.size }
    }

    private fun pageArrives() {
        rule.runOnIdle {
            songs = songs + List(PageSize) { (songs.size + it).toLong() }
            loading = false
        }
        rule.waitForIdle()
    }

    @Test
    fun everyPageIsFetchedBeforeItPlays() = fetchesEveryPage()

    @Test
    fun everyPageIsFetchedWhenTheWholeListSaysItIsLoading() {
        wholeListLoads = true
        fetchesEveryPage()
    }

    private fun fetchesEveryPage() {
        pageArrives()
        assertEquals(CarStart.Loading, start)
        pageArrives()
        assertEquals(CarStart.Loading, start)
        pageArrives()
        assertEquals(CarStart.Ready, start)
        assertEquals(2, requests)
        assertEquals("never ready with a part", setOf(pages * PageSize), seen.filter { it.first == CarStart.Ready }.map { it.second }.toSet())
    }

    @Test
    fun aFailedPagePlaysWhatIsThere() {
        pageArrives()
        rule.runOnIdle {
            error = UiText.Literal("no network")
            loading = false
        }
        rule.waitForIdle()
        assertEquals(CarStart.Ready, start)
        assertEquals("not asked again and again", 1, requests)
    }

    @Test
    fun aPageWithoutNewSongsIsTheLast() {
        pageArrives()
        rule.runOnIdle { loading = false }
        rule.waitForIdle()
        assertEquals(CarStart.Ready, start)
        assertEquals(1, requests)
    }

    @Test
    fun slowPagesDoNotKeepTheDriverWaiting() = startsAfterAWhile()

    @Test
    fun slowPagesDoNotKeepTheDriverWaitingWhenTheWholeListSaysItIsLoading() {
        wholeListLoads = true
        startsAfterAWhile()
    }

    private fun startsAfterAWhile() {
        rule.mainClock.advanceTimeBy(20_000)
        rule.waitForIdle()
        assertEquals("the first page is always waited for", CarStart.Loading, start)
        pageArrives()
        rule.mainClock.advanceTimeBy(5_000)
        rule.waitForIdle()
        assertEquals(CarStart.Loading, start)
        rule.mainClock.advanceTimeBy(5_000)
        rule.waitForIdle()
        assertEquals(CarStart.Ready, start)
    }

    private companion object {
        const val PageSize = 12
    }
}
