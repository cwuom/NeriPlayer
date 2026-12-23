/**
 * @neri 1
 * @id starter.page
 * @name 自己的页面
 * @name:en Page of your own
 * @description 加一个页面，在媒体库的顶栏放一个按钮打开它
 * @description:en Adds a page and a button in the title bar of Library that opens it
 * @color #5B8DEF
 * @icon M4 4H20V8H4ZM4 10H11V20H4ZM13 10H20V20H13Z
 * @permission ui.page
 * @permission ui.bar
 * @permission storage
 * @result 媒体库右上角多一个按钮，点了打开你的页面，里面能写内容、放开关和列表
 * @result:en A new button at the top right of Library that opens your page, with text, a switch and a list
 */

import { blocks } from './lib/blocks.js'

const ICON = 'M4 4H20V8H4ZM4 10H11V20H4ZM13 10H20V20H13Z'

//zh TODO: 标题写在 i18n 里，换成你的，每种语言都改
//en TODO: the title is in i18n. Change it there in every language
const title = neri.t('title')

//zh 打开页面和下拉刷新时运行 load，返回的内容由应用来画
//en load runs when the page opens and on pull to refresh. The app draws what it returns
neri.ui.page({ id: 'main', title, icon: ICON, load: (params, page) => blocks(page) })

//zh place 也可以是 home.top 或 explore.top；想做成一个标签就用 neri.ui.tab
//en place can also be home.top or explore.top. Use neri.ui.tab to show the page as a tab
neri.ui.button({ id: 'main', place: 'library.top', title, icon: ICON, page: 'main' })
