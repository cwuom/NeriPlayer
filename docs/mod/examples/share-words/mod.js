/**
 * @neri 1
 * @id com.example.share-words
 * @name %name%
 * @version 1.0.0
 * @author NeriPlayer
 * @description %description%
 * @color #D06A8C
 * @icon M4 4H20V16H12L7 20.500V16H4ZM7 8V10H17V8ZM7 11.500V13.500H14V11.500Z
 * @permission ui.share
 * @setting {"key":"style","type":"select","title":"%settings.style%","default":"plain","options":[{"value":"plain","title":"%settings.plain%"},{"value":"warm","title":"%settings.warm%"},{"value":"time","title":"%settings.time%"}]}
 * @setting {"key":"link","type":"switch","title":"%settings.link%","default":true}
 */

// 一个模组，四种语言。代码里没有一句给用户看的话，全部在 i18n 里：
// 清单和设置项用 %键% 取，代码里用 neri.t('键') 取。想加一种语言，复制一个文件翻译好就行，代码不用动。

import { sentence } from './lib/sentence.js'

neri.hook('share.text', ({ song, url }) => {
  const words = sentence(neri.settings.get('style'), song, new Date().getHours())
  return url && neri.settings.get('link') ? `${words}\n${url}` : words
})
