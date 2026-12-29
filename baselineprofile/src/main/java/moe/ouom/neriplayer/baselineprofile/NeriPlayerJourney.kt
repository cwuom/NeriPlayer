package moe.ouom.neriplayer.baselineprofile

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.xmlpull.v1.XmlPullParser
import java.util.Locale
import java.util.regex.Pattern

internal val targetPackage: String =
    requireNotNull(InstrumentationRegistry.getArguments().getString("targetAppId")) {
        "targetAppId instrumentation argument is missing"
    }

private const val FIXTURE_RECEIVER = "moe.ouom.neriplayer.benchmark.BaselineProfileFixtureReceiver"
private const val FIXTURE_ACTION = "moe.ouom.neriplayer.benchmark.PREPARE_STARTUP"
private const val UI_TIMEOUT_MS = 15_000L
private const val FIXTURE_ATTEMPTS = 3
private const val FIXTURE_RETRY_DELAY_MS = 500L

private val navigationLabelNames = listOf("nav_home", "nav_explore", "nav_library", "nav_settings")
private val navigationLabels: List<Pattern> by lazy { navigationLabelNames.map { localizedLabel(it) } }

// 设置首页上几个控件种类最全的入口
private val settingsPageLabels: List<Pattern> by lazy {
    listOf("settings_page_now_playing", "settings_page_home_start", "settings_page_accounts").map { localizedLabel(it) }
}

private val settingsSearchLabel: Pattern by lazy { localizedLabel("settings_search_hint") }

private val queueNextLabel: Pattern by lazy { localizedLabel("selection_queue_next") }

private val podcastTabLabel: Pattern by lazy { localizedLabel("podcast_tab") }
private val podcastDiscoverLabel: Pattern by lazy { localizedLabel("podcast_discover") }
private val podcastHotLabel: Pattern by lazy { localizedLabel("podcast_hot") }

// 被测应用可以单独设语言，从它声明的语言里解析文案，不依赖测试进程的语言
private val localizedContexts: List<Context> by lazy {
    val target = InstrumentationRegistry.getInstrumentation().context.createPackageContext(targetPackage, 0)
    target.resources.getXml(target.resourceId("locales_config", "xml")).use { parser ->
        buildList {
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType != XmlPullParser.START_TAG || parser.name != "locale") continue
                val tag = requireNotNull(parser.getAttributeValue("http://schemas.android.com/apk/res/android", "name"))
                add(target.createConfigurationContext(Configuration().apply { setLocale(Locale.forLanguageTag(tag)) }))
            }
            check(isNotEmpty()) { "no locales declared in $targetPackage" }
        }
    }
}

internal fun localizedLabel(vararg names: String): Pattern {
    val ids = names.map { localizedContexts.first().resourceId(it, "string") }
    val labels = localizedContexts.flatMap { localized ->
        ids.map { localized.getString(it) }
    }.distinct()
    return Pattern.compile(labels.joinToString("|") { Pattern.quote(it) })
}

private fun Context.resourceId(name: String, type: String): Int {
    val id = resources.getIdentifier(name, type, targetPackage)
    check(id != 0) { "$type/$name not found in $targetPackage" }
    return id
}

/** 通过 benchmark 变体里的 fixture 设置首启引导状态，返回前写入已落盘。 */
internal fun MacrobenchmarkScope.setOnboardingCompleted(completed: Boolean) {
    sendStartupFixture("--ez onboardingCompleted $completed")
}

/** 换播放页的样式，正在运行的应用会马上跟着换。[id] 见 NowPlayingStyle */
internal fun MacrobenchmarkScope.setNowPlayingStyle(id: String) = sendStartupFixture("--es playerStyle $id")

/** 没登录时，海外地区看不到播客那一页；跑在哪里的设备都要走同一条路 */
internal fun MacrobenchmarkScope.useMainlandContent() = sendStartupFixture("--es contentRegion MAINLAND_CHINA")

private fun MacrobenchmarkScope.sendStartupFixture(extra: String) {
    val command = "am broadcast -a $FIXTURE_ACTION -n $targetPackage/$FIXTURE_RECEIVER $extra"
    // 刚 force-stop 的进程可能还在退出，广播会落到旧进程上丢失，短暂等待后重发
    val outputs = mutableListOf<String>()
    repeat(FIXTURE_ATTEMPTS) {
        val output = device.executeShellCommand(command)
        if ("result=-1" in output) return
        outputs += output.trim()
        Thread.sleep(FIXTURE_RETRY_DELAY_MS)
    }
    error("startup fixture failed: ${outputs.joinToString(" | ")}")
}

internal fun MacrobenchmarkScope.waitForMainScreen() {
    val explore = navigationLabels[1]
    check(device.wait(Until.hasObject(By.desc(explore)), UI_TIMEOUT_MS)) {
        "main screen navigation did not appear"
    }
}

internal fun MacrobenchmarkScope.waitForOnboarding() {
    check(device.wait(Until.hasObject(By.pkg(targetPackage).depth(0)), UI_TIMEOUT_MS)) {
        "onboarding did not appear"
    }
    device.waitForIdle()
}

/**
 * 清掉被测应用的数据，回到刚安装的状态。点歌 fixture 留下的大歌单和 2000 首播放队列会在每次冷启动时恢复，
 * 同一次 instrumentation 里后跑的启动、切页旅程要先清掉，测到的工作量才和单独运行时一致。
 */
internal fun clearTargetAppData() {
    val output = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        .executeShellCommand("pm clear $targetPackage")
    check("Success" in output) { "pm clear failed: ${output.trim()}" }
}

/** 依次进入每个底部标签并上下滑动，覆盖首屏后最常走的列表与切页路径。 */
internal fun MacrobenchmarkScope.browseMainTabs() {
    navigationLabels.forEach { label ->
        // 首页标签可被用户关闭，找不到就跳过
        val tab = device.findObject(By.desc(label)) ?: return@forEach
        tab.click()
        device.waitForIdle()
        fling(Direction.DOWN)
        fling(Direction.UP)
    }
}

/** 依次打开几个设置页并上下滑动。 */
internal fun MacrobenchmarkScope.browseSettingsPages() {
    // 选中的标签只剩文字、没有描述，找不到说明已经停在设置页
    device.findObject(By.desc(navigationLabels[3]))?.click()
    device.waitForIdle()
    var opened = 0
    settingsPageLabels.forEach { label ->
        // 入口可能在首屏之外或随版本调整，找不到就跳过
        val entry = device.findObject(By.text(label)) ?: return@forEach
        entry.click()
        device.waitForIdle()
        fling(Direction.DOWN)
        fling(Direction.UP)
        // 宽屏把设置首页一直放在旁边，它的搜索框还看得见，这时再按返回会离开设置
        if (!device.hasObject(By.text(settingsSearchLabel))) device.pressBack()
        check(device.wait(Until.hasObject(By.text(label)), UI_TIMEOUT_MS)) { "settings home did not return" }
        device.waitForIdle()
        opened++
    }
    check(opened > 0) { "no settings page could be opened" }
}

/** 停在歌单里滑动并连着切歌：列表行、迷你播放器和换歌后的主题取色都在这条路径上。 */
internal fun MacrobenchmarkScope.scrollAndSkipInPlaylist() {
    repeat(SKIP_ROUNDS) {
        fling(Direction.DOWN)
        device.pressKeyCode(KeyEvent.KEYCODE_MEDIA_NEXT)
        Thread.sleep(SKIP_SETTLE_MS)
    }
    repeat(SKIP_ROUNDS) { fling(Direction.UP) }
}

/** 生成 benchmark 歌单（2000 首本地歌、8 张大封面、逐行歌词），已存在时复用。 */
internal fun MacrobenchmarkScope.preparePlaybackFixture() {
    val command = "am broadcast -a $PLAYBACK_FIXTURE_ACTION -n $targetPackage/$FIXTURE_RECEIVER"
    val output = device.executeShellCommand(command)
    check("result=-1" in output) { "playback fixture failed: ${output.trim()}" }
}

/** 从媒体库进入 benchmark 歌单，返回前首屏歌曲已可见。 */
internal fun MacrobenchmarkScope.openBenchmarkPlaylist() {
    val library = device.findObject(By.desc(navigationLabels[2]))
        ?: error("library tab not found")
    library.click()
    // 切标签动画期间点击可能落空，等界面空闲后再点，仍未打开就重试一次
    repeat(PLAYLIST_OPEN_ATTEMPTS) {
        device.waitForIdle()
        clickBenchmarkPlaylist()
        if (awaitTrackRows(prepareViewport = true).size >= MIN_LISTED_TRACKS) {
            device.waitForIdle()
            return
        }
    }
    error("benchmark playlist did not open")
}

/** 点首屏第 [index] 首可见的歌并等播放页展开，再返回歌单；歌单排序可由用户更改，不按曲名定位。 */
internal fun MacrobenchmarkScope.playSongAndOpenNowPlaying(index: Int) {
    openNowPlaying(index)
    closeNowPlaying()
}

internal fun MacrobenchmarkScope.openNowPlaying(index: Int) {
    // 返回动画结束前只露出部分行，等界面空闲后再取
    device.waitForIdle()
    val rows = awaitTrackRows()
    check(rows.size >= MIN_LISTED_TRACKS) { "only ${rows.size} benchmark tracks visible" }
    // 迷你播放器也显示曲名且在最下方，只点最上面几行
    rows[index % (MIN_LISTED_TRACKS - 1)].click()
    check(device.wait(Until.hasObject(By.desc(nowPlayingFavoriteLabel)), UI_TIMEOUT_MS)) {
        "now playing did not open"
    }
    // 留出展开动画、封面取色和歌词首帧的时间，这段帧都计入测量
    Thread.sleep(NOW_PLAYING_SETTLE_MS)
}

internal fun MacrobenchmarkScope.closeNowPlaying() {
    device.pressBack()
    check(device.wait(Until.gone(By.desc(nowPlayingFavoriteLabel)), UI_TIMEOUT_MS)) {
        "now playing did not close"
    }
    device.waitForIdle()
}

/** 在播放页左右滑动封面切歌，手指拖着、松手滑过去、旁边两张封面的准备都在这条路径上。 */
internal fun MacrobenchmarkScope.swipeCovers() {
    val left = device.displayWidth / 4
    val right = device.displayWidth - left
    listOf(right to left, right to left, left to right).forEach { (from, to) ->
        device.swipe(from, coverY, to, coverY, COVER_SWIPE_STEPS)
        Thread.sleep(SKIP_SETTLE_MS)
    }
}

/** 「经典唱片」样式点一下唱片就是歌词，看几句、滑一下再回到唱片。 */
internal fun MacrobenchmarkScope.readLyricsFromRecord() {
    device.click(device.displayWidth / 2, coverY)
    Thread.sleep(LYRICS_READ_MS)
    val middle = device.displayHeight / 2
    device.swipe(device.displayWidth / 2, middle, device.displayWidth / 2, middle - device.displayHeight / 5, REVEAL_ROWS_STEPS)
    Thread.sleep(LYRICS_READ_MS)
    device.pressBack()
    Thread.sleep(NOW_PLAYING_SETTLE_MS)
    check(device.hasObject(By.desc(nowPlayingFavoriteLabel))) { "the record did not come back from the lyrics" }
}

/** 长按选中几首歌，从托盘上插到队列里。托盘收回以后还停在歌单。 */
internal fun MacrobenchmarkScope.queueSelectedSongs() {
    device.waitForIdle()
    val rows = awaitTrackRows().take(MIN_LISTED_TRACKS - 1).map { it.visibleCenter }
    check(rows.size == MIN_LISTED_TRACKS - 1) { "only ${rows.size} benchmark tracks to select" }
    // 停着不动的滑动就是长按，按住的时间不受界面刷新影响
    rows.first().let { device.swipe(it.x, it.y, it.x, it.y, LONG_PRESS_STEPS) }
    check(device.wait(Until.hasObject(By.text(queueNextLabel)), UI_TIMEOUT_MS)) { "selection tray did not rise" }
    rows.drop(1).forEach {
        device.click(it.x, it.y)
        device.waitForIdle()
    }
    device.findObject(By.text(queueNextLabel)).click()
    check(device.wait(Until.gone(By.text(queueNextLabel)), UI_TIMEOUT_MS)) { "selection tray did not go away" }
    device.waitForIdle()
}

/** 媒体库的播客页：发现、热门列表和一档播客的详情。列表来自网络，取不到时不能悄悄生成一份缺了播客的 profile。 */
internal fun MacrobenchmarkScope.browsePodcasts() {
    checkNotNull(device.findObject(By.desc(navigationLabels[2]))) { "library tab not found" }.click()
    device.waitForIdle()
    revealLibraryTab(podcastTabLabel).click()
    device.waitForIdle()
    // 没有登录时直接就是发现页
    device.findObject(By.text(podcastDiscoverLabel))?.click()
    check(device.wait(Until.hasObject(By.text(podcastHotLabel)), UI_TIMEOUT_MS)) { "podcasts did not load" }
    Thread.sleep(PODCAST_LOAD_MS)
    repeat(2) { fling(Direction.DOWN) }
    device.click(device.displayWidth / 2, device.displayHeight / 2)
    check(device.wait(Until.gone(By.text(podcastTabLabel)), UI_TIMEOUT_MS)) { "podcast page did not open, is there a network?" }
    Thread.sleep(PODCAST_LOAD_MS)
    repeat(2) { fling(Direction.DOWN) }
    fling(Direction.UP)
    device.pressBack()
    device.waitForIdle()
}

// 媒体库的标签横着排，靠后的要先滑出来
private fun MacrobenchmarkScope.revealLibraryTab(label: Pattern): UiObject2 {
    repeat(MAX_TAB_SCROLLS) {
        device.findObject(By.text(label))?.let { return it }
        val tabs = device.findObjects(By.scrollable(true)).minByOrNull { it.visibleBounds.height() } ?: error("library tabs not found")
        val bounds = tabs.visibleBounds
        device.swipe(bounds.right - bounds.width() / 5, bounds.centerY(), bounds.left + bounds.width() / 5, bounds.centerY(), COVER_SWIPE_STEPS)
        device.waitForIdle()
    }
    return checkNotNull(device.findObject(By.text(label))) { "library tab $label not found" }
}

private const val PLAYBACK_FIXTURE_ACTION = "moe.ouom.neriplayer.benchmark.PREPARE_PLAYBACK"
private const val BENCHMARK_PLAYLIST_NAME = "NeriBench"
private const val NOW_PLAYING_SETTLE_MS = 1_500L
private const val SKIP_ROUNDS = 2
// 留出封面取色和主题切换的时间
private const val SKIP_SETTLE_MS = 1_500L
private const val PLAYLIST_OPEN_ATTEMPTS = 2

// 一步 5 毫秒
private const val COVER_SWIPE_STEPS = 24
private const val LONG_PRESS_STEPS = 160
private const val LYRICS_READ_MS = 2_500L
private const val PODCAST_LOAD_MS = 3_000L
private const val MAX_TAB_SCROLLS = 4

// 手机竖屏的封面在上半屏
private val MacrobenchmarkScope.coverY: Int get() = device.displayHeight * 36 / 100

private val benchmarkTrackTitle: Pattern = Pattern.compile("track-\\d{4}")

// 歌单首屏至少露出这么多行才算打开；迷你播放器最多再贡献一个同名文本
private const val MIN_LISTED_TRACKS = 5
private const val ROW_POLL_INTERVAL_MS = 200L
private const val MAX_REVEAL_SCROLLS = 2
private const val REVEAL_ROWS_STEPS = 100

// 切页动画还没结束时，界面可能已经空闲，等歌单或列表的位置稳定再操作
private fun MacrobenchmarkScope.clickBenchmarkPlaylist() {
    val deadline = SystemClock.uptimeMillis() + UI_TIMEOUT_MS
    var previous: Rect? = null
    var scrollsLeft = MAX_REVEAL_SCROLLS
    while (SystemClock.uptimeMillis() < deadline) {
        try {
            val row = device.findObject(By.text(BENCHMARK_PLAYLIST_NAME))
            // 短屏下歌单可能被迷你播放器挡住，选较高的列表以避开横向标签栏
            val bounds = row?.visibleBounds ?: device.findObjects(By.scrollable(true))
                .map { it.visibleBounds }.maxByOrNull { it.height() }
            if (bounds != null && bounds == previous) {
                if (row != null) {
                    row.click()
                    return
                }
                // 首次滑动有时只收起大标题
                if (scrollsLeft > 0) {
                    scrollsLeft--
                    revealRows(bounds)
                }
            }
            previous = bounds
        } catch (_: StaleObjectException) {
            // 恢复队列时列表可能重新创建，仍在本次等待期限内重新定位
            previous = null
        }
        Thread.sleep(ROW_POLL_INTERVAL_MS)
    }
    error("benchmark playlist not listed")
}

// 在列表中间滑动，避开上下操作栏
private fun MacrobenchmarkScope.revealRows(bounds: Rect) {
    val x = bounds.centerX()
    val y = bounds.centerY()
    device.swipe(x, y, x, y - bounds.height() / 3, REVEAL_ROWS_STEPS)
    device.waitForIdle()
}

// 合成曲名都占一行，高度不一说明有标题被遮住，迷你播放器里的同名文本也不能点击
private fun MacrobenchmarkScope.hasPlaylistTargets(rows: List<UiObject2>): Boolean {
    val targets = rows.take(MIN_LISTED_TRACKS - 1)
    if (targets.map { it.visibleBounds.height() }.distinct().size != 1) return false
    val tracks = device.findObjects(By.text(benchmarkTrackTitle).hasAncestor(By.scrollable(true)))
    return targets.all { it in tracks }
}

/** 轮询到首屏行数足够或超时（未预编译时 2000 首歌单首开明显更慢），按从上到下排序返回。 */
private fun MacrobenchmarkScope.awaitTrackRows(prepareViewport: Boolean = false): List<UiObject2> {
    val deadline = SystemClock.uptimeMillis() + UI_TIMEOUT_MS
    var scrollsLeft = if (prepareViewport) MAX_REVEAL_SCROLLS else 0
    var rows = emptyList<UiObject2>()
    while (SystemClock.uptimeMillis() < deadline) {
        try {
            rows = device.findObjects(By.text(benchmarkTrackTitle)).sortedBy { it.visibleBounds.top }
            if (rows.size >= MIN_LISTED_TRACKS && (!prepareViewport || hasPlaylistTargets(rows))) return rows
            if (scrollsLeft > 0 && rows.isNotEmpty()) {
                val list = device.findObject(By.scrollable(true).hasDescendant(By.text(benchmarkTrackTitle)))
                if (list != null) {
                    scrollsLeft--
                    revealRows(list.visibleBounds)
                }
            }
        } catch (_: StaleObjectException) {
            rows = emptyList()
        }
        Thread.sleep(ROW_POLL_INTERVAL_MS)
    }
    return if (prepareViewport) emptyList() else rows
}

// 播放页标题栏的收藏按钮只在播放页出现；循环按钮平板横屏的迷你播放器上也有，返回后仍可见，不能用来判断开合
private val nowPlayingFavoriteLabel: Pattern by lazy {
    localizedLabel("nowplaying_favorite", "nowplaying_favorited")
}

private fun MacrobenchmarkScope.fling(direction: Direction) {
    // 列表重组后旧节点会失效，每次都重新查找；仍然失效就跳过这一次
    val list = device.findObject(By.scrollable(true)) ?: return
    try {
        // 避开系统手势区，防止 fling 被当成返回或回到桌面
        list.setGestureMargin(device.displayWidth / 5)
        list.fling(direction)
    } catch (_: StaleObjectException) {
        return
    }
    device.waitForIdle()
}
