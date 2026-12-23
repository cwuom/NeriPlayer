/**
 * @neri 1
 * @id starter.home
 * @name 自己的首页
 * @name:en Home of your own
 * @description 用自己的一页代替应用的首页，从最近听过的歌开始
 * @description:en Replaces the Home page of the app with a page of yours, starting with the songs you heard last
 * @color #6C7BD9
 * @icon M12 3.500L3 11V20.500H9.500V14.500H14.500V20.500H21V11Z
 * @permission ui.home
 * @permission ui.page
 * @permission history.read
 * @permission player.control
 * @result 首页换成你的这一页：上次听的歌、最近听过的和听了多久。在设置的首页里随时能换回去
 * @result:en Home becomes your page: the song you heard last, recent songs and how long you listened. Settings has a way back to the usual Home
 */

import { blocks } from './lib/blocks.js'

neri.ui.page({
  id: 'home',
  //zh TODO: 标题写在 i18n 里，换成你的，每种语言都改
  //en TODO: the title is in i18n. Change it there in every language
  title: neri.t('title'),
  icon: 'Home',
  //zh 听完歌回到首页时重新取一次
  //en Load again when you come back to Home
  refreshOnShow: true,
  load: blocks,
})

//zh 首页换成上面那一页。写 null 就还回去
//en Puts the page above in place of Home. null gives it back
neri.ui.home({ page: 'home' })
