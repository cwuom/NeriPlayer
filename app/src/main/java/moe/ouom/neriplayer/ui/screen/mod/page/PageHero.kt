package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.mod.page.HeroBlock
import moe.ouom.neriplayer.mod.page.PageCoverShape
import moe.ouom.neriplayer.ui.screen.artist.CreatorExpandableText
import moe.ouom.neriplayer.ui.screen.artist.CreatorHeroBanner
import moe.ouom.neriplayer.ui.screen.mod.rememberModIcon
import moe.ouom.neriplayer.ui.theme.NeriDesign

/** 页面最上面的大图，和应用自己的歌手页是同一块。没有大图时把封面虚化了铺在后面 */
@Composable
internal fun PageHero(block: HeroBlock, scene: PageScene) = Column(
    Modifier.fillMaxWidth().padding(horizontal = LocalPageInset.current), verticalArrangement = Arrangement.spacedBy(14.dp)
) {
    val icon = rememberModIcon(block.icon)
    CreatorHeroBanner(
        block.title, subtitle = block.detail, summaryItems = block.facts,
        height = if (block.cover == null && block.backdrop == null) PlainHeroHeight else HeroHeight,
        leading = if (block.cover == null && icon == null) null else ({ HeroCover(block, icon, scene) })
    ) { HeroBackdrop(block, scene) }
    if (block.buttons.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        block.buttons.forEach { PageButton(it, scene) }
    }
    if (block.description.isNotEmpty()) CreatorExpandableText(block.description, collapsedMaxLines = 3, Modifier.padding(horizontal = 4.dp))
}

@Composable
private fun HeroCover(block: HeroBlock, icon: ImageVector?, scene: PageScene) = PagePicture(
    block.cover, HERO_COVER_PIXELS, scene.offlineMode, if (block.shape == PageCoverShape.Round) CircleShape else NeriDesign.tokens.coverLargeShape,
    Modifier.width(if (block.shape == PageCoverShape.Wide) 132.dp else 96.dp).aspectRatio(coverRatio(block.shape))
) { icon?.let { Icon(it, contentDescription = null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) } }

/** 虚化要到 Android 12 才有，更早的系统上只是放大的封面 */
@Composable
private fun HeroBackdrop(block: HeroBlock, scene: PageScene) {
    val own = block.backdrop
    val scheme = MaterialTheme.colorScheme
    // 深色主题里的主色很浅，上面的白字看不清，换成它的深色版本
    val fill = if (scheme.surface.luminance() < 0.5f) listOf(scheme.primaryContainer, scheme.tertiaryContainer) else listOf(scheme.primary, scheme.tertiary)
    Box(Modifier.fillMaxSize().background(Brush.linearGradient(fill)))
    val picture = own ?: block.cover ?: return
    PagePicture(
        picture, HERO_PIXELS, scene.offlineMode, RectangleShape,
        if (own != null) Modifier.fillMaxSize() else Modifier.fillMaxSize().graphicsLayer {
            scaleX = BLUR_ZOOM
            scaleY = BLUR_ZOOM
        }.blur(BlurRadius)
    )
}

private val HeroHeight = 300.dp
private val PlainHeroHeight = 180.dp
private val BlurRadius = 28.dp
private const val BLUR_ZOOM = 1.2f
private const val HERO_PIXELS = 1_080
private const val HERO_COVER_PIXELS = 320
