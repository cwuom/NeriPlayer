package moe.ouom.neriplayer.ui.effect.glass

internal enum class AdvancedGlassRole {
    MiniPlayer,
    BottomNavigation,
    NavigationRail,
    SelectionTray,
    ScreenTopTab,
    SettingsGroup,
    SettingsHeader,
    SettingsSection,
    PlaylistSheet,
    SemanticCard,
    ExploreTag,
    ThemeModeToggle,
    InlineControl
}

internal fun isGlobalAdvancedGlassNavigation(role: AdvancedGlassRole): Boolean =
    role == AdvancedGlassRole.MiniPlayer || role == AdvancedGlassRole.BottomNavigation ||
        role == AdvancedGlassRole.NavigationRail

/** 开启液态玻璃以后边缘会折射的，都是悬浮在页面上的一整块 */
internal fun refractsAdvancedGlass(role: AdvancedGlassRole): Boolean =
    isGlobalAdvancedGlassNavigation(role) || role == AdvancedGlassRole.SelectionTray

internal fun advancedGlassRegionNavigationOwner(role: AdvancedGlassRole, navigationOwner: Any?): Any? =
    if (isGlobalAdvancedGlassNavigation(role)) null else navigationOwner
