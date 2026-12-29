package moe.ouom.neriplayer.ui.screen.playlist

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.playback.rememberFirstIndexIn
import moe.ouom.neriplayer.ui.playback.rememberPlayingSongLookup
import moe.ouom.neriplayer.common.search.SearchTextMatcher
import moe.ouom.neriplayer.ui.navigation.miniplayer.MiniPlayerRevealOnPageChange
import kotlin.time.Duration.Companion.milliseconds

internal fun shouldRequestPlaylistSearchFocus(
    showSearch: Boolean,
    selectionMode: Boolean,
    autoShowKeyboard: Boolean
): Boolean {
    return showSearch && !selectionMode && autoShowKeyboard
}

internal fun shouldTransferPlaylistSearchFocus(
    showSearch: Boolean,
    selectionMode: Boolean,
    searchFieldComposed: Boolean,
    searchInputFocused: Boolean,
    searchQuery: String
): Boolean {
    return showSearch &&
        !selectionMode &&
        searchFieldComposed &&
        (searchInputFocused || searchQuery.isNotBlank())
}

internal fun shouldShowPlaylistSearch(
    showSearch: Boolean,
    selectionMode: Boolean
): Boolean {
    return showSearch && !selectionMode
}

internal fun resolvePlaylistSearchFieldOffsetPx(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffsetPx: Int,
    expandedOffsetPx: Int
): Int {
    if (firstVisibleItemIndex > 0) return 0
    return (expandedOffsetPx - firstVisibleItemScrollOffsetPx).coerceAtLeast(0)
}

internal fun shouldComposePlaylistSearchSlot(
    searchVisible: Boolean,
    visibilityProgress: Float
): Boolean {
    return searchVisible || visibilityProgress > 0.001f
}

@Composable
internal fun playlistModernSearchVisibilityProgress(
    searchVisible: Boolean,
    label: String
): Float {
    val progress by animateFloatAsState(
        targetValue = if (searchVisible) 1f else 0f,
        // 调用端统一应用缓动曲线，避免弹簧进度再次缓动后在中段突然加速
        animationSpec = tween(durationMillis = 300, easing = LinearEasing),
        label = label
    )
    return progress.coerceIn(0f, 1f)
}

internal fun resolvePlaylistEasedProgress(progress: Float): Float {
    return FastOutSlowInEasing.transform(progress.coerceIn(0f, 1f))
}

internal fun resolvePlaylistDockedSearchSlotProgress(
    searchVisibilityProgress: Float,
    dockedRevealProgress: Float
): Float {
    return searchVisibilityProgress.coerceIn(0f, 1f) *
        resolvePlaylistEasedProgress(dockedRevealProgress)
}

internal fun resolvePlaylistHeaderSearchAlpha(
    searchVisibilityProgress: Float,
    chromeCollapseProgress: Float
): Float {
    return resolvePlaylistEasedProgress(searchVisibilityProgress) *
        (1f - resolvePlaylistEasedProgress(chromeCollapseProgress))
}

internal fun resolvePlaylistSearchDockedProgress(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffsetPx: Int,
    expandedOffsetPx: Int
): Float {
    if (firstVisibleItemIndex > 0) return 1f
    if (expandedOffsetPx <= 0) return 0f
    return (firstVisibleItemScrollOffsetPx.toFloat() / expandedOffsetPx)
        .coerceIn(0f, 1f)
}

internal fun resolvePlaylistDockedSearchRevealProgress(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffsetPx: Int,
    revealDistancePx: Int
): Float {
    if (firstVisibleItemIndex <= 1) return 0f
    if (firstVisibleItemIndex > 2) return 1f
    if (revealDistancePx <= 0) return 1f
    return (firstVisibleItemScrollOffsetPx.toFloat() / revealDistancePx)
        .coerceIn(0f, 1f)
}

@Composable
internal fun rememberPlaylistDockedSearchRevealProgress(listState: LazyListState, enabled: Boolean): Float {
    if (!enabled) return 0f
    val distancePx = with(LocalDensity.current) { PlaylistModernDockedSearchSlotHeight.roundToPx() }
    return remember(listState, distancePx) {
        derivedStateOf {
            resolvePlaylistDockedSearchRevealProgress(
                listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset, distancePx
            )
        }
    }.value
}

internal fun resolvePlaylistDockedSearchGlassColor(
    playlistColor: Color,
    isDarkSurface: Boolean
): Color {
    val playlistLuminance = playlistColor.luminance()
    return when {
        isDarkSurface && playlistLuminance > 0.58f -> Color.White.copy(alpha = 0.14f)
        isDarkSurface -> Color.Black.copy(alpha = 0.28f)
        else -> Color.White.copy(alpha = if (playlistLuminance < 0.34f) 0.42f else 0.50f)
    }
}

@Composable
internal fun playlistModernDockedSearchGlassColor(
    playlistColor: Color
): Color {
    return resolvePlaylistDockedSearchGlassColor(
        playlistColor = playlistColor,
        isDarkSurface = playlistModernUsesDarkSurface()
    )
}

internal fun resolvePlaylistSearchListTopPaddingPx(
    searchVisible: Boolean,
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffsetPx: Int,
    revealDistancePx: Int,
    dockedSlotHeightPx: Int
): Int {
    if (!searchVisible) return 0
    val safeDockedSlotHeight = dockedSlotHeightPx.coerceAtLeast(0)
    if (firstVisibleItemIndex <= 1) return 0
    if (firstVisibleItemIndex > 2) return safeDockedSlotHeight
    if (revealDistancePx <= 0) return safeDockedSlotHeight
    val progress = (firstVisibleItemScrollOffsetPx.toFloat() / revealDistancePx)
        .coerceIn(0f, 1f)
    return (safeDockedSlotHeight * progress).toInt()
}

internal fun resolvePlaylistSearchInputSyncValue(
    inputValue: TextFieldValue,
    lastSynchronizedQuery: String,
    query: String
): TextFieldValue? {
    return when {
        inputValue.composition == null && inputValue.text == lastSynchronizedQuery -> TextFieldValue(
            text = query,
            selection = TextRange(query.length)
        )
        inputValue.composition == null &&
            query.isBlank() &&
            inputValue.text.isBlank() -> TextFieldValue(
            text = query,
            selection = TextRange.Zero
        )
        else -> null
    }
}

@Stable
internal class PlaylistSearchUiState(
    val visible: MutableState<Boolean>,
    val query: MutableState<String>
)

@Composable
internal fun rememberPlaylistSearchUiState(): PlaylistSearchUiState {
    val visible = rememberSaveable { mutableStateOf(false) }
    val query = rememberSaveable { mutableStateOf("") }
    return remember(visible, query) { PlaylistSearchUiState(visible, query) }
}

@Composable
internal fun rememberPlaylistSearchInputState(
    query: String,
    onQueryChange: (String) -> Unit,
    delayMillis: Long = 80L
): MutableState<TextFieldValue> {
    MiniPlayerRevealOnPageChange { query }
    val inputState = remember {
        mutableStateOf(
            TextFieldValue(
                text = query,
                selection = TextRange(query.length)
            )
        )
    }
    val lastSynchronizedQueryState = remember { mutableStateOf(query) }
    LaunchedEffect(query, block = syncPlaylistSearchInput(inputState, lastSynchronizedQueryState, query))
    LaunchedEffect(
        inputState.value,
        block = debouncePlaylistSearchQuery(inputState, query, delayMillis, onQueryChange)
    )
    return inputState
}

private fun syncPlaylistSearchInput(
    inputState: MutableState<TextFieldValue>,
    lastSynchronizedQueryState: MutableState<String>,
    query: String
): suspend CoroutineScope.() -> Unit = {
    resolvePlaylistSearchInputSyncValue(
        inputValue = inputState.value,
        lastSynchronizedQuery = lastSynchronizedQueryState.value,
        query = query
    )?.let { synchronizedValue ->
        inputState.value = synchronizedValue
    }
    lastSynchronizedQueryState.value = query
}

private fun debouncePlaylistSearchQuery(
    inputState: MutableState<TextFieldValue>,
    query: String,
    delayMillis: Long,
    onQueryChange: (String) -> Unit
): suspend CoroutineScope.() -> Unit = {
    val pendingQuery = inputState.value.text
    if (pendingQuery != query) {
        delay(delayMillis.milliseconds)
        if (inputState.value.text == pendingQuery) {
            onQueryChange(pendingQuery)
        }
    }
}

internal fun shouldBuildPlaylistSearchIndex(
    searchVisible: Boolean,
    query: String
): Boolean = searchVisible || query.isNotBlank()

@Composable
internal fun rememberPlayingSongIndex(songs: List<SongItem>, currentSong: SongItem?): Int =
    rememberPlayingSongLookup(currentSong).rememberFirstIndexIn(songs)

@Composable
private fun playlistSearchLocaleTags(): String {
    val configuration = Configuration(LocalConfiguration.current)
    configuration.setLocales(LocalResources.current.configuration.locales)
    return configuration.locales.toLanguageTags()
}

@Composable
internal fun rememberPlaylistSearchContext(): Context {
    val context = LocalContext.current
    val localeTags = playlistSearchLocaleTags()
    return remember(context, localeTags) {
        val configuration = Configuration().apply {
            setLocales(LocaleList.forLanguageTags(localeTags))
        }
        context.createConfigurationContext(configuration)
    }
}

private class PlaylistSearchIndexState<T>(
    val owner: Any,
    val index: SearchTextMatcher.Index<T>
)

private class PlaylistSearchResultState<T>(
    val index: PlaylistSearchIndexState<T>,
    val query: String,
    val items: List<T>
)

@Composable
internal fun <T> rememberPlaylistSearchResults(
    query: String,
    items: List<T>,
    tokens: (T) -> Iterable<Any?>,
    buildIndex: Boolean = true,
    /** [tokens] 还读了 [items] 以外的东西时传进来，它变了索引也要重建 */
    extra: Any? = null
): List<T> {
    if (!buildIndex) return items
    return rememberPlaylistSearchResultsOrNull(query, items, tokens, extra).orEmpty()
}

/** 索引或排名还没跟上当前查询时返回 null，让页面能区分等待和确实没有匹配 */
@Composable
internal fun <T> rememberPlaylistSearchResultsOrNull(
    query: String,
    items: List<T>,
    tokens: (T) -> Iterable<Any?>,
    extra: Any? = null
): List<T>? {
    val localeTags = playlistSearchLocaleTags()
    val indexOwner = remember(items, localeTags, extra) { Any() }
    val preparedIndex by produceState<PlaylistSearchIndexState<T>?>(null, indexOwner) {
        value = withContext(Dispatchers.Default) {
            PlaylistSearchIndexState(indexOwner, SearchTextMatcher.index(items, tokens))
        }
    }
    val activeIndex = preparedIndex?.takeIf { it.owner === indexOwner }
    val displayedItems by produceState<PlaylistSearchResultState<T>?>(
        initialValue = null,
        key1 = activeIndex,
        key2 = query
    ) {
        value = activeIndex?.let { index ->
            PlaylistSearchResultState(index, query, rankPlaylistSearchResults(items, index.index, query))
        }
    }
    if (query.isBlank()) return items
    return displayedItems?.takeIf { it.index === activeIndex && it.query == query }?.items
}

private suspend fun <T> rankPlaylistSearchResults(
    items: List<T>,
    index: SearchTextMatcher.Index<T>?,
    query: String
): List<T> = if (index == null) items else withContext(Dispatchers.Default) { index.filterAndRank(query) }

internal val PlaylistHeroSearchTopPadding = 22.dp
private val PlaylistDockedSearchTopPadding = 10.dp
private val PlaylistDockedSearchBottomPadding = 8.dp
private val PlaylistSearchFieldMinHeight = 60.dp
internal val PlaylistModernDockedSearchSlotHeight =
    PlaylistDockedSearchTopPadding +
        PlaylistSearchFieldMinHeight +
        PlaylistDockedSearchBottomPadding

private val PlaylistSearchFieldShape = RoundedCornerShape(18.dp)

private fun Modifier.focusRequesterIfPresent(focusRequester: FocusRequester?): Modifier =
    if (focusRequester == null) this else focusRequester(focusRequester)

private data class PlaylistSearchGlassStyle(
    val fallbackColor: Color,
    val tintColor: Color,
    val contentColor: Color,
    val accentColor: Color,
    val focusedBorderColor: Color,
    val unfocusedBorderColor: Color
)

@Composable
private fun resolvePlaylistSearchGlassStyle(
    glassColor: Color?,
    playlistColor: Color?,
    isDarkSurface: Boolean,
    progress: Float,
    fallbackContentColor: Color,
    fallbackAccentColor: Color
): PlaylistSearchGlassStyle {
    if (glassColor == null) {
        return PlaylistSearchGlassStyle(
            fallbackColor = interpolatePlaylistColor(
                start = Color.White.copy(alpha = 0.16f),
                end = playlistModernSheetFallbackColor(hasCustomBackground = false),
                fraction = progress
            ),
            tintColor = interpolatePlaylistColor(
                start = Color.White.copy(alpha = 0.28f),
                end = playlistModernSheetTintColor(hasCustomBackground = false),
                fraction = progress
            ),
            contentColor = fallbackContentColor,
            accentColor = fallbackAccentColor,
            focusedBorderColor = interpolatePlaylistColor(
                start = Color.White.copy(alpha = 0.42f),
                end = fallbackAccentColor.copy(alpha = 0.58f),
                fraction = progress
            ),
            unfocusedBorderColor = interpolatePlaylistColor(
                start = Color.White.copy(alpha = 0.18f),
                end = fallbackContentColor.copy(alpha = 0.20f),
                fraction = progress
            )
        )
    }

    val usesDarkContent = glassColor.luminance() > 0.48f
    val contentColor = if (usesDarkContent) {
        Color(0xFF22252D)
    } else {
        Color.White.copy(alpha = 0.94f)
    }
    val playlistTint = playlistColor?.copy(alpha = if (isDarkSurface) 0.16f else 0.10f)
        ?: glassColor
    return PlaylistSearchGlassStyle(
        fallbackColor = glassColor,
        tintColor = interpolatePlaylistColor(
            start = glassColor,
            end = playlistTint,
            fraction = 0.22f
        ),
        contentColor = contentColor,
        accentColor = contentColor.copy(alpha = 0.92f),
        focusedBorderColor = contentColor.copy(alpha = if (usesDarkContent) 0.20f else 0.18f),
        unfocusedBorderColor = contentColor.copy(alpha = if (usesDarkContent) 0.12f else 0.10f)
    )
}

@Composable
internal fun PlaylistModernStableSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    focusRequester: FocusRequester?,
    dockedProgress: Float,
    modifier: Modifier = Modifier,
    glassColor: Color? = null,
    onFocusChanged: ((Boolean) -> Unit)? = null,
    inputState: MutableState<TextFieldValue>? = null
) {
    val resolvedInputState = inputState ?: rememberPlaylistSearchInputState(
        query = query,
        onQueryChange = onQueryChange
    )
    val progress = dockedProgress.coerceIn(0f, 1f)
    val visualColors = LocalPlaylistHeroVisualColors.current
    val fallbackContentColor = interpolatePlaylistColor(
        start = Color.White,
        end = playlistModernSheetContentColor(),
        fraction = progress
    )
    val fallbackAccentColor = interpolatePlaylistColor(
        start = visualColors.accentOr(MaterialTheme.colorScheme.primary),
        end = visualColors.readableAccentOr(MaterialTheme.colorScheme.primary),
        fraction = progress
    )
    val glassStyle = resolvePlaylistSearchGlassStyle(
        glassColor = glassColor,
        playlistColor = visualColors?.background,
        isDarkSurface = playlistModernUsesDarkSurface(),
        progress = progress,
        fallbackContentColor = fallbackContentColor,
        fallbackAccentColor = fallbackAccentColor
    )
    val contentColor = glassStyle.contentColor
    val accentColor = glassStyle.accentColor
    val fieldModifier = modifier
        .fillMaxWidth()
        .padding(
            start = interpolatePlaylistDp(20.dp, 16.dp, progress),
            top = interpolatePlaylistDp(0.dp, PlaylistDockedSearchTopPadding, progress),
            end = interpolatePlaylistDp(20.dp, 16.dp, progress),
            bottom = interpolatePlaylistDp(0.dp, PlaylistDockedSearchBottomPadding, progress)
        )
    val searchFieldContent: @Composable () -> Unit = {
        OutlinedTextField(
            value = resolvedInputState.value,
            onValueChange = { resolvedInputState.value = it },
            modifier = Modifier
                .fillMaxWidth()
                .height(PlaylistSearchFieldMinHeight)
                .focusRequesterIfPresent(focusRequester)
                .onFocusChanged { state -> onFocusChanged?.invoke(state.isFocused) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null
                )
            },
            placeholder = {
                Text(
                    text = placeholder,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge,
            shape = PlaylistSearchFieldShape,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = contentColor,
                unfocusedTextColor = contentColor.copy(alpha = 0.94f),
                cursorColor = accentColor,
                focusedBorderColor = glassStyle.focusedBorderColor,
                unfocusedBorderColor = glassStyle.unfocusedBorderColor,
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                focusedLeadingIconColor = contentColor.copy(alpha = 0.86f),
                unfocusedLeadingIconColor = contentColor.copy(alpha = 0.74f),
                focusedPlaceholderColor = contentColor.copy(alpha = 0.70f),
                unfocusedPlaceholderColor = contentColor.copy(alpha = 0.62f)
            )
        )
    }
    AdvancedGlassSurface(
        role = AdvancedGlassRole.SemanticCard,
        modifier = fieldModifier,
        shape = PlaylistSearchFieldShape,
        fallbackColor = glassStyle.fallbackColor,
        tintColor = glassStyle.tintColor
    ) {
        searchFieldContent()
    }
}

@Composable
internal fun PlaylistModernHeroSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onFocusChanged: ((Boolean) -> Unit)? = null,
    inputState: MutableState<TextFieldValue>? = null
) {
    val resolvedInputState = inputState ?: rememberPlaylistSearchInputState(
        query = query,
        onQueryChange = onQueryChange
    )
    val visualColors = LocalPlaylistHeroVisualColors.current
    val accentColor = visualColors.accentOr(MaterialTheme.colorScheme.primary)
    AdvancedGlassSurface(
        role = AdvancedGlassRole.SemanticCard,
        modifier = modifier.fillMaxWidth(),
        shape = PlaylistSearchFieldShape,
        fallbackColor = Color.White.copy(alpha = 0.16f),
        tintColor = Color.White.copy(alpha = 0.28f),
        // 头部是不透明的实色。它已经盖住了场景背景的模糊结果。
        sampleBackdrop = false
    ) {
        OutlinedTextField(
            value = resolvedInputState.value,
            onValueChange = { resolvedInputState.value = it },
            modifier = Modifier
                .fillMaxWidth()
                .height(PlaylistSearchFieldMinHeight)
                .focusRequesterIfPresent(focusRequester)
                .onFocusChanged { state -> onFocusChanged?.invoke(state.isFocused) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null
                )
            },
            placeholder = {
                Text(
                    text = placeholder,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge,
            shape = PlaylistSearchFieldShape,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White.copy(alpha = 0.94f),
                cursorColor = accentColor,
                focusedBorderColor = Color.White.copy(alpha = 0.42f),
                unfocusedBorderColor = Color.White.copy(alpha = 0.18f),
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                focusedLeadingIconColor = Color.White.copy(alpha = 0.86f),
                unfocusedLeadingIconColor = Color.White.copy(alpha = 0.74f),
                focusedPlaceholderColor = Color.White.copy(alpha = 0.70f),
                unfocusedPlaceholderColor = Color.White.copy(alpha = 0.62f)
            )
        )
    }
}

@Composable
internal fun PlaylistModernDockedSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onFocusChanged: ((Boolean) -> Unit)? = null,
    inputState: MutableState<TextFieldValue>? = null
) {
    val resolvedInputState = inputState ?: rememberPlaylistSearchInputState(
        query = query,
        onQueryChange = onQueryChange
    )
    val visualColors = LocalPlaylistHeroVisualColors.current
    val glassColor = playlistModernDockedSearchGlassColor(
        playlistColor = visualColors.backgroundOr(MaterialTheme.colorScheme.primary)
    )
    val glassStyle = resolvePlaylistSearchGlassStyle(
        glassColor = glassColor,
        playlistColor = visualColors?.background,
        isDarkSurface = playlistModernUsesDarkSurface(),
        progress = 1f,
        fallbackContentColor = playlistModernSheetContentColor(),
        fallbackAccentColor = visualColors.readableAccentOr(MaterialTheme.colorScheme.primary)
    )
    val contentColor = glassStyle.contentColor
    val accentColor = glassStyle.accentColor

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = 16.dp,
                top = PlaylistDockedSearchTopPadding,
                end = 16.dp,
                bottom = PlaylistDockedSearchBottomPadding
            )
    ) {
        AdvancedGlassSurface(
            role = AdvancedGlassRole.SemanticCard,
            modifier = Modifier.fillMaxWidth(),
            shape = PlaylistSearchFieldShape,
            fallbackColor = glassStyle.fallbackColor,
            tintColor = glassStyle.tintColor
        ) {
            OutlinedTextField(
                value = resolvedInputState.value,
                onValueChange = { resolvedInputState.value = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(PlaylistSearchFieldMinHeight)
                    .focusRequesterIfPresent(focusRequester)
                    .onFocusChanged { state -> onFocusChanged?.invoke(state.isFocused) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null
                    )
                },
                placeholder = {
                    Text(
                        text = placeholder,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge,
                shape = PlaylistSearchFieldShape,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = contentColor,
                    unfocusedTextColor = contentColor.copy(alpha = 0.92f),
                    cursorColor = accentColor,
                    focusedBorderColor = glassStyle.focusedBorderColor,
                    unfocusedBorderColor = glassStyle.unfocusedBorderColor,
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedLeadingIconColor = contentColor.copy(alpha = 0.84f),
                    unfocusedLeadingIconColor = contentColor.copy(alpha = 0.68f),
                    focusedPlaceholderColor = contentColor.copy(alpha = 0.58f),
                    unfocusedPlaceholderColor = contentColor.copy(alpha = 0.50f)
                )
            )
        }
    }
}

@Composable
internal fun PlaylistModernDockedSearchSlot(
    revealProgress: Float,
    coverUrl: String?,
    offlineMode: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    focusRequester: FocusRequester?,
    dockedProgress: Float,
    modifier: Modifier = Modifier,
    onFocusChanged: ((Boolean) -> Unit)? = null,
    inputState: MutableState<TextFieldValue>? = null
) {
    val slotProgress = revealProgress.coerceIn(0f, 1f)
    val slotAlpha = resolvePlaylistEasedProgress(slotProgress)
    if (!shouldComposePlaylistSearchSlot(searchVisible = false, visibilityProgress = slotProgress)) {
        return
    }
    val density = LocalDensity.current
    PlaylistModernVisualColorsProvider(
        coverUrl = coverUrl,
        offlineMode = offlineMode
    ) {
        val visualColors = LocalPlaylistHeroVisualColors.current
        val glassColor = playlistModernDockedSearchGlassColor(
            playlistColor = visualColors.backgroundOr(MaterialTheme.colorScheme.primary)
        )
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(
                    interpolatePlaylistDp(
                        start = 0.dp,
                        end = PlaylistModernDockedSearchSlotHeight,
                        fraction = slotProgress
                    )
                )
                .clipToBounds()
                .graphicsLayer {
                    alpha = slotAlpha
                }
        ) {
            PlaylistModernStableSearchField(
                query = query,
                onQueryChange = onQueryChange,
                placeholder = placeholder,
                focusRequester = focusRequester,
                onFocusChanged = onFocusChanged,
                dockedProgress = dockedProgress,
                glassColor = glassColor,
                modifier = Modifier.graphicsLayer {
                    translationY = with(density) {
                        ((1f - slotAlpha) * -8.dp.toPx())
                    }
                },
                inputState = inputState
            )
        }
    }
}
