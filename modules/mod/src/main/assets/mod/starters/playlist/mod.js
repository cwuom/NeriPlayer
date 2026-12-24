/**
 * @neri 1
 * @id starter.playlist
 * @name 歌单工具
 * @name:en Playlist tools
 * @description 从歌曲菜单把歌放进选中的歌单，也能把播放队列存成歌单
 * @description:en Puts a song into a playlist you pick, and saves the queue as a playlist
 * @color #3E9C7C
 * @icon M4 5H16V7H4ZM4 9.500H16V11.500H4ZM4 14H11V16H4ZM16 13H18V16H21V18H18V21H16V18H13V16H16Z
 * @permission ui.menu
 * @permission ui.dialog
 * @permission ui.toast
 * @permission player.read
 * @permission library.read
 * @permission library.write
 * @setting {"key":"save","type":"button","title":"%save.button%"}
 * @result 每首歌的菜单里多一项，点了以后弹出歌单让你选；模组的设置里多一个按钮
 * @result:en A new action on every song that lets you pick a playlist, and a button in the mod's settings
 */

import { putInto } from './lib/put-into.js'
import { saveQueue } from './lib/save-queue.js'

neri.menu({
  id: 'add',
  //zh TODO: 换成你要的图标，文字写在 i18n 里。图标可以从图标库里挑
  //en TODO: change the icon, the text is in i18n. The library has many icons to choose from
  title: neri.t('add.menu'),
  icon: 'M11 5H13V11H19V13H13V19H11V13H5V11H11Z',
  onClick: putInto,
})

//zh 用户点了设置里的按钮
//en Runs when the button in the settings is tapped
neri.settings.onClick('save', saveQueue)
