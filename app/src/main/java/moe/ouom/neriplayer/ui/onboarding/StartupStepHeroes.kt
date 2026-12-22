package moe.ouom.neriplayer.ui.onboarding

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Celebration
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR

private class StartupHeroContent(
    val icon: ImageVector?,
    val lobes: Int,
    @param:StringRes val title: Int,
    @param:StringRes val description: Int
)

/** 每一步的徽记和标题；徽记的瓣数各不相同，翻页时一种形状变成另一种 */
private val StartupHeroes: Map<StartupStep, StartupHeroContent> = mapOf(
    StartupStep.Language to StartupHeroContent(null, 9, AppR.string.onboarding_title, AppR.string.onboarding_subtitle),
    StartupStep.Style to StartupHeroContent(
        Icons.Rounded.Palette, 6, AppR.string.onboarding_style_title, AppR.string.onboarding_style_desc
    ),
    StartupStep.Motion to StartupHeroContent(
        Icons.Rounded.Animation, 8, AppR.string.onboarding_motion_title, AppR.string.onboarding_motion_desc
    ),
    StartupStep.Privacy to StartupHeroContent(
        Icons.Rounded.Shield, 5, AppR.string.disclaimer_title, AppR.string.disclaimer_intro
    ),
    StartupStep.Platforms to StartupHeroContent(
        Icons.Rounded.Hub, 7, AppR.string.onboarding_platforms_title, AppR.string.onboarding_platforms_desc
    ),
    StartupStep.Permissions to StartupHeroContent(
        Icons.Rounded.NotificationsActive, 4, AppR.string.onboarding_permissions_title, AppR.string.onboarding_permissions_desc
    ),
    StartupStep.PlaybackControls to StartupHeroContent(
        Icons.Rounded.PlayCircle, 10, AppR.string.onboarding_controls_title, AppR.string.onboarding_controls_desc
    ),
    StartupStep.Lyrics to StartupHeroContent(
        Icons.Rounded.Subtitles, 8, AppR.string.onboarding_lyrics_title, AppR.string.onboarding_lyrics_desc
    ),
    StartupStep.Ai to StartupHeroContent(
        Icons.Rounded.AutoAwesome, 6, AppR.string.onboarding_ai_title, AppR.string.onboarding_ai_desc
    ),
    StartupStep.Personalize to StartupHeroContent(
        Icons.Rounded.Brush, 12, AppR.string.onboarding_personalize_title, AppR.string.onboarding_personalize_desc
    ),
    StartupStep.BackupRestore to StartupHeroContent(
        Icons.Rounded.CloudSync, 6, AppR.string.onboarding_backup_restore_title, AppR.string.onboarding_backup_restore_desc
    ),
    StartupStep.LearningGuide to StartupHeroContent(
        Icons.Rounded.Celebration, 12, AppR.string.onboarding_finish_title, AppR.string.onboarding_finish_desc
    )
)

@Composable
internal fun startupHeroSpec(step: StartupStep, tabletLandscape: Boolean): StartupHeroSpec {
    val hero = StartupHeroes.getValue(step)
    val description = if (step == StartupStep.PlaybackControls && tabletLandscape) {
        AppR.string.onboarding_controls_landscape_desc
    } else {
        hero.description
    }
    return StartupHeroSpec(hero.icon, hero.lobes, stringResource(hero.title), stringResource(description))
}

@Composable
internal fun StartupHeroFor(
    step: StartupStep,
    tabletLandscape: Boolean,
    layout: StartupHeroLayout,
    visibilityScope: AnimatedVisibilityScope
) {
    StartupStepHero(
        spec = startupHeroSpec(step, tabletLandscape),
        layout = layout,
        visibilityScope = visibilityScope,
        accessory = {
            if (step == StartupStep.Language) {
                StartupGreetingTicker(greetings = startupGreetings())
                Spacer(Modifier.height(10.dp))
            }
        }
    )
}

@Composable
private fun startupGreetings(): List<String> {
    val raw = stringResource(AppR.string.onboarding_welcome_greetings)
    return remember(raw) { raw.split('|').map(String::trim).filter(String::isNotEmpty) }
}
