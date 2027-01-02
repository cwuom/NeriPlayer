package moe.ouom.neriplayer.ui.screen.tab.home

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.  If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.screen.tab.home/HomeForYouCards
 * Created: 2026/12/16
 */

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Radio
import moe.ouom.neriplayer.core.player.heartbeat.playAllStartIndex
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.account.NeteaseAccountSelectorChips
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.roaming.NeteaseRoaming
import moe.ouom.neriplayer.core.roaming.NeteaseRoamingState
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.netease.recommend.NeteaseRoamingMode
import moe.ouom.neriplayer.platform.netease.recommend.NeteaseRoamingModes
import moe.ouom.neriplayer.ui.component.playback.roaming.NeteaseRoamingChip
import moe.ouom.neriplayer.ui.component.playback.roaming.NeteaseRoamingSheet
import moe.ouom.neriplayer.ui.component.playback.roaming.neteaseRoamingModeTitleRes
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.util.currentWindowWidthDp
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomeSongSource
import moe.ouom.neriplayer.util.media.fastScrollableImageRequest

private val ForYouCardSpacing = 12.dp
private val ForYouBlockTopPadding = 6.dp
private val ForYouTabletCardHeight = 188.dp
private val DailyCardMinHeight = 172.dp
private const val DailyCoverCount = 3

/** 日历页多久核对一次今天的日期；只在页面可见时跑 */
private const val TodayRefreshIntervalMs = 60_000L
private val DailyCardBase = Color(0xFF26262B)

/** 窄于这个宽度的窗口用小一号的封面，给标题留出位置 */
private val DailyCompactWindowWidth = 400.dp

/** 模糊后的封面普遍发灰，提一点饱和度让卡片有颜色 */
private val DailyBackdropFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.6f) })

/** 首页卡片上直接露出的模式，其余的进「全部场景」面板里选 */
internal val HomeRoamingFeaturedModeIds = listOf(
    "DEFAULT", "FAMILIAR", "EXPLORE", "NIGHT_EMO", "RELAX", "FOCUS", "SLEEP_HELP", "EXERCISE", "CURE", "RAINY"
)

@Composable
private fun homeForYouCardShape(): Shape =
    if (NeriDesign.isClean) NeriDesign.tokens.cardShape else RoundedCornerShape(28.dp)

/**
 * 「每日推荐」「私人漫游」两张卡片。手机上竖排，平板上相邻的两张并排成一行。
 */
@Composable
internal fun HomeForYouCards(sources: List<NeteaseHomeSongSource>, env: HomeMajorSectionEnv) {
    if (isHomeTabletLayout(currentWindowWidthDp()) && sources.size > 1) {
        val showDailyAccountSelector = sources.any { it == NeteaseHomeSongSource.DAILY_RECOMMEND } &&
            env.ui.radarSongSections.any { it.source == NeteaseHomeSongSource.DAILY_RECOMMEND }
        Column(modifier = Modifier.padding(top = ForYouBlockTopPadding)) {
            if (showDailyAccountSelector) {
                // 平板卡片高度固定，账号胶囊放在卡片外，避免多账号时把日推内容挤扁
                NeteaseAccountSelectorChips(
                    modifier = Modifier.padding(bottom = ForYouCardSpacing),
                    idleContainer = Color.White.copy(alpha = 0.14f),
                    idleContent = Color.White
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(ForYouCardSpacing)) {
                sources.forEach { source ->
                    HomeForYouCard(
                        source,
                        env,
                        Modifier.weight(1f).height(ForYouTabletCardHeight),
                        showAccountSelector = false
                    )
                }
            }
        }
    } else {
        Column(
            modifier = Modifier.padding(top = ForYouBlockTopPadding),
            verticalArrangement = Arrangement.spacedBy(ForYouCardSpacing)
        ) {
            sources.forEach { source -> HomeForYouCard(source, env, Modifier.fillMaxWidth()) }
        }
    }
}

@Composable
private fun HomeForYouCard(
    source: NeteaseHomeSongSource,
    env: HomeMajorSectionEnv,
    modifier: Modifier,
    showAccountSelector: Boolean = true
) {
    if (source == NeteaseHomeSongSource.DAILY_RECOMMEND) {
        val section = env.ui.radarSongSections.firstOrNull { it.source == source }?.section ?: return
        Column(modifier) {
            if (showAccountSelector) {
                // 多账号时在卡片上方提供账号切换，切换后首页日推自动刷新到所选账号
                NeteaseAccountSelectorChips(
                    idleContainer = Color.White.copy(alpha = 0.14f),
                    idleContent = Color.White
                )
            }
            HomeDailyRecommendCard(
                section = section,
                onOpen = { env.onSongSectionMore(source) },
                onPlay = { env.onSongClick(section.items, playAllStartIndex(section.items, shuffled = false)) },
                offlineMode = env.offlineMode,
                modifier = Modifier.fillMaxWidth()
            )
        }
    } else {
        HomeRoamingCard(modifier)
    }
}

/**
 * 每日推荐卡片：点卡片进完整列表，点「播放全部」从第一首开始放。
 *
 * 背景是第一首歌封面的预模糊小图，右侧叠三张封面；数据没到时卡片照样占位，
 * 只是把副标题换成加载 / 失败提示，避免首页结构在加载前后跳动。
 */
@Composable
internal fun HomeDailyRecommendCard(
    section: HomeSectionState<SongItem>,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    offlineMode: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val covers = remember(section.items) { homeDailyCoverUrls(section.items) }
    val backdrop = remember(context, covers, offlineMode) {
        covers.firstOrNull()?.let { homeFeaturedLabelBackdropRequest(context, it, offlineMode) }
    }
    Box(
        modifier = modifier
            .heightIn(min = DailyCardMinHeight)
            .clip(homeForYouCardShape())
            .background(DailyCardBase)
            .clickable(role = Role.Button, onClick = onOpen)
    ) {
        if (backdrop != null) {
            AsyncImage(
                model = backdrop,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                colorFilter = DailyBackdropFilter,
                modifier = Modifier.matchParentSize()
            )
        }
        Box(
            Modifier
                .matchParentSize()
                .background(Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.54f), Color.Black.copy(alpha = 0.20f))))
        )
        Row(
            modifier = Modifier.padding(start = 18.dp, top = 18.dp, bottom = 18.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DailyDateLeaf()
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = stringResource(CoreCommonR.string.home_netease_daily_songs),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = homeDailyCardSubtitle(section),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.76f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 10.dp, bottom = 16.dp)
                )
                DailyPlayPill(enabled = section.items.isNotEmpty(), loading = section.loading, onClick = onPlay)
            }
            if (covers.isNotEmpty()) {
                Spacer(Modifier.width(12.dp))
                DailyCoverDeck(covers, offlineMode)
            }
        }
    }
}

internal fun homeDailyCoverUrls(songs: List<SongItem>): List<String> = songs.asSequence()
    .mapNotNull { song -> song.coverUrl?.takeIf { it.isNotBlank() } }
    .distinct()
    .take(DailyCoverCount)
    .toList()

@Composable
private fun homeDailyCardSubtitle(section: HomeSectionState<SongItem>): String = when {
    section.items.isNotEmpty() ->
        stringResource(CoreCommonR.string.home_daily_card_subtitle, section.items.size)
    section.loading -> stringResource(CoreCommonR.string.home_loading)
    section.error != null -> section.error.asString()
    else -> stringResource(CoreCommonR.string.home_section_empty)
}

/** 日历页：上面月份、下面日期，网易云日推的标志性元素 */
@Composable
private fun DailyDateLeaf() {
    val locale = LocalConfiguration.current.locales[0]
    val today = rememberToday()
    val month = remember(locale, today) { DateTimeFormatter.ofPattern("MMM", locale).format(today) }
    val day = today.dayOfMonth
    Column(
        modifier = Modifier
            .size(width = 44.dp, height = 48.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(Color.White.copy(alpha = 0.16f)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = month,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.78f),
            maxLines = 1
        )
        Text(
            text = day.toString(),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = Color.White,
            maxLines = 1
        )
    }
}

/** 今天的日期。回到前台时重新取，卡片开着跨过零点也会跟着换 */
@Composable
private fun rememberToday(): LocalDate {
    val lifecycleOwner = LocalLifecycleOwner.current
    val today by produceState(LocalDate.now(), lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = LocalDate.now()
                delay(TodayRefreshIntervalMs)
            }
        }
    }
    return today
}

@Composable
private fun DailyPlayPill(enabled: Boolean, loading: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .height(40.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(CircleShape)
            .background(Color.White)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(start = 12.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (loading && !enabled) {
            CircularProgressIndicator(Modifier.size(16.dp), color = Color.Black, strokeWidth = 2.dp)
        } else {
            Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.Black, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = stringResource(CoreCommonR.string.home_daily_card_play),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = Color.Black,
            maxLines = 1
        )
    }
}

/** 三张封面叠成一摞：最前面一张最大，后面两张逐级缩小、压暗，各从右侧探出一截 */
@Composable
private fun DailyCoverDeck(covers: List<String>, offlineMode: Boolean) {
    val context = LocalContext.current
    val compact = currentWindowWidthDp() < DailyCompactWindowWidth
    val frontSize = if (compact) 84.dp else 104.dp
    val peek = if (compact) 16.dp else 20.dp
    Box(Modifier.size(width = frontSize + peek * (covers.size - 1), height = frontSize)) {
        covers.indices.reversed().forEach { index ->
            val request = remember(context, covers[index], offlineMode) {
                fastScrollableImageRequest(context, covers[index], sizePx = 320, offlineMode = offlineMode)
            }
            val size = frontSize * (1f - 0.14f * index)
            val shape = RoundedCornerShape(size * 0.16f)
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = frontSize + peek * index - size)
                    .size(size)
                    .clip(shape)
                    .background(Color.White.copy(alpha = 0.12f))
                    .drawWithContent {
                        drawContent()
                        drawRect(Color.Black.copy(alpha = 0.22f * index))
                    }
                    .border(1.dp, Color.White.copy(alpha = 0.16f), shape)
            )
        }
    }
}

/** 私人漫游卡片：胶囊一点就按那个模式开播，点卡片其余位置打开完整的模式面板 */
@Composable
internal fun HomeRoamingCard(modifier: Modifier = Modifier) {
    val station = NeteaseRoaming.station
    val state by station.state.collectAsStateWithLifecycle()
    var showSheet by remember { mutableStateOf(false) }
    HomeRoamingCardContent(
        state = state,
        onStart = station::start,
        onStop = station::stop,
        onOpenSheet = { showSheet = true },
        modifier = modifier
    )
    if (showSheet) {
        NeteaseRoamingSheet(
            state = state,
            onSelect = { mode ->
                station.start(mode)
                showSheet = false
            },
            onStop = {
                station.stop()
                showSheet = false
            },
            onDismiss = { showSheet = false }
        )
    }
}

@Composable
internal fun HomeRoamingCardContent(
    state: NeteaseRoamingState,
    onStart: (NeteaseRoamingMode) -> Unit,
    onStop: () -> Unit,
    onOpenSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val containerAlpha = if (LocalHasCustomBackground.current) HomeOverImageCardAlpha else 1f
    val content = colors.onPrimaryContainer
    // 渐变底上的小部件统一用半透明的 surface 垫底，比直接压一层灰更通透
    val frosted = colors.surface.copy(alpha = 0.58f)
    Column(
        modifier = modifier
            .clip(homeForYouCardShape())
            .background(
                Brush.linearGradient(
                    listOf(
                        colors.primaryContainer.copy(alpha = containerAlpha),
                        colors.tertiaryContainer.copy(alpha = containerAlpha)
                    )
                )
            )
            .clickable(role = Role.Button, onClick = onOpenSheet)
            .padding(vertical = 16.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RoamingGlyph(active = state.mode != null, tint = content, container = frosted)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(CoreCommonR.string.home_netease_private_fm),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = content,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = homeRoamingCardSubtitle(state),
                    style = MaterialTheme.typography.bodySmall,
                    color = content.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            RoamingToggleButton(
                state = state,
                onClick = { if (state.mode == null) onStart(NeteaseRoamingModes.DEFAULT) else onStop() }
            )
        }
        Spacer(Modifier.height(14.dp))
        RoamingChipRow(state.mode, frosted, onStart, onOpenSheet)
    }
}

@Composable
private fun homeRoamingCardSubtitle(state: NeteaseRoamingState): String {
    val mode = state.mode ?: return stringResource(CoreCommonR.string.roaming_card_idle_subtitle)
    val title = stringResource(neteaseRoamingModeTitleRes(mode))
    return stringResource(
        if (state.starting) CoreCommonR.string.roaming_card_starting_subtitle
        else CoreCommonR.string.roaming_card_active_subtitle,
        title
    )
}

@Composable
private fun RoamingGlyph(active: Boolean, tint: Color, container: Color) {
    Box(
        modifier = Modifier
            .size(42.dp)
            .background(container, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = if (active) Icons.Outlined.GraphicEq else Icons.Outlined.Radio,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
    }
}

/** 没在漫游时是「开始」（默认模式），漫游中是「结束」；取第一批歌期间转圈且不可点 */
@Composable
private fun RoamingToggleButton(state: NeteaseRoamingState, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val active = state.mode != null
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(colors.primary)
            .clickable(enabled = !state.starting, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (state.starting) {
            CircularProgressIndicator(Modifier.size(18.dp), color = colors.onPrimary, strokeWidth = 2.dp)
        } else {
            Icon(
                imageVector = if (active) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                contentDescription = stringResource(
                    if (active) CoreCommonR.string.roaming_stop else CoreCommonR.string.roaming_start
                ),
                tint = colors.onPrimary
            )
        }
    }
}

@Composable
private fun RoamingChipRow(
    activeMode: NeteaseRoamingMode?,
    chipContainer: Color,
    onStart: (NeteaseRoamingMode) -> Unit,
    onOpenSheet: () -> Unit
) {
    val modes = remember { HomeRoamingFeaturedModeIds.mapNotNull(NeteaseRoamingModes::byId) }
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(modes, key = { it.id }) { mode ->
            NeteaseRoamingChip(
                text = stringResource(neteaseRoamingModeTitleRes(mode)),
                selected = activeMode == mode,
                onClick = { onStart(mode) },
                idleContainer = chipContainer
            )
        }
        item(key = "all") {
            NeteaseRoamingChip(
                text = stringResource(CoreCommonR.string.roaming_all_scenes),
                selected = false,
                onClick = onOpenSheet,
                idleContainer = chipContainer,
                trailingIcon = Icons.AutoMirrored.Outlined.KeyboardArrowRight
            )
        }
    }
}
