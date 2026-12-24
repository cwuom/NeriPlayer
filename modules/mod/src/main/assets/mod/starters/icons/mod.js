/**
 * @neri 1
 * @id starter.icons
 * @name 图标和文字
 * @name:en Icons and text
 * @description 换掉底部导航栏的图标，改写界面上的文字
 * @description:en Replaces navigation icons and interface text
 * @color #E0A030
 * @icon M4 4H11V11H4ZM13 4H20V11H13ZM4 13H11V20H4ZM16.500 12.500L20.500 16.500L16.500 20.500L12.500 16.500Z
 * @permission ui.icon
 * @permission ui.text
 * @result 底部导航栏换上你挑的图标，首页的问候语也变了
 * @result:en The navigation bar shows the icons you picked, and the greeting on Home changes
 * @needs 图标可以从图标库里挑，也可以准备几个 SVG
 * @needs:en Pick icons from the library, or have a few SVG files ready
 */

//zh 图标是 24×24 画布上的 SVG 路径。不写 color 时跟随主题，深浅色都清楚。
//en An icon is an SVG path on a 24×24 canvas. Without a color it follows the theme.
//zh 可以换的位置有 nav.home、nav.explore、nav.library、nav.settings 和 home.title。编辑页的“图标”里能挑，也能贴 SVG
//en The slots are nav.home, nav.explore, nav.library, nav.settings and home.title. Pick or paste icons under Icons in the editor
//icons
//zh TODO: 换成你的图标
//en TODO: use your icon
neri.ui.icon('nav.home', {
  layers: { path: 'M4 11L12 4L20 11V20H4Z', stroke: 1.8 },
  selected: 'M4 11L12 4L20 11V20H4Z',
})
//end

//zh 键是应用里的字符串名，值是新的文字。权限说明和模组页面里的文字不能改
//en Keys are the string names of the app. Text about permissions and on the mod pages cannot be changed
//zh TODO: 换成你要改的文字
//en TODO: change the text
neri.ui.text('zh', { home_greeting_morning: '早，今天听点什么' })
neri.ui.text('*', { home_greeting_morning: 'Morning. What shall we play?' })
