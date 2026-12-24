/**
 * @neri 1
 * @id com.example.mood-diary
 * @name %name%
 * @version 1.0.0
 * @author NeriPlayer
 * @description %description%
 * @color #7A6BD0
 * @icon M5 3H19V21H5ZM7 5V19H17V5ZM12 8A3 3 0 1 1 12 14A3 3 0 1 1 12 8Z
 * @permission player.read
 * @permission storage
 * @permission ui.page
 * @permission ui.bar
 */

// 带图片的页面：四张图随包一起装，写路径就能显示，不联网也看得到。
// 两个页面的内容在 lib/pages.js，读写记录在 lib/diary.js，文字在 i18n。

import { moodPage, overviewPage } from './lib/pages.js'

const title = neri.t('name')

neri.ui.page({ id: 'moods', title, icon: 'Photo', description: neri.t('description'), refreshOnShow: true, load: overviewPage })
neri.ui.page({ id: 'mood', title: neri.t('mood'), load: moodPage })
neri.ui.button({ id: 'moods', place: 'library.top', title, icon: 'Photo', page: 'moods' })
