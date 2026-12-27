package moe.ouom.neriplayer.navigation

import android.content.Intent
import moe.ouom.neriplayer.data.model.navigation.LauncherShortcutAction
import moe.ouom.neriplayer.data.model.navigation.LauncherShortcutRequest

const val ACTION_LAUNCHER_SHORTCUT_CONTINUE_PLAYBACK =
    "moe.ouom.neriplayer.action.CONTINUE_PLAYBACK"
const val ACTION_LAUNCHER_SHORTCUT_EXPLORE =
    "moe.ouom.neriplayer.action.OPEN_EXPLORE"
const val ACTION_LAUNCHER_SHORTCUT_LIBRARY =
    "moe.ouom.neriplayer.action.OPEN_LIBRARY"
const val ACTION_LAUNCHER_SHORTCUT_SHUFFLE_FAVORITES =
    "moe.ouom.neriplayer.action.SHUFFLE_FAVORITES"

fun launcherShortcutActionFromIntentAction(action: String?): LauncherShortcutAction? {
    return when (action) {
        ACTION_LAUNCHER_SHORTCUT_CONTINUE_PLAYBACK ->
            LauncherShortcutAction.ContinuePlayback
        ACTION_LAUNCHER_SHORTCUT_EXPLORE ->
            LauncherShortcutAction.OpenExplore
        ACTION_LAUNCHER_SHORTCUT_LIBRARY ->
            LauncherShortcutAction.OpenLibrary
        // 车机媒体中心和系统应用信息页的“设置”按钮
        Intent.ACTION_APPLICATION_PREFERENCES ->
            LauncherShortcutAction.OpenSettings
        ACTION_LAUNCHER_SHORTCUT_SHUFFLE_FAVORITES ->
            LauncherShortcutAction.ShuffleFavorites
        else -> null
    }
}

fun launcherShortcutMainTabRoute(action: LauncherShortcutAction): String? {
    return when (action) {
        LauncherShortcutAction.OpenExplore -> Destinations.Explore.route
        LauncherShortcutAction.OpenLibrary -> Destinations.Library.route
        LauncherShortcutAction.OpenSettings -> Destinations.Settings.route
        LauncherShortcutAction.ContinuePlayback,
        LauncherShortcutAction.ShuffleFavorites -> null
    }
}
