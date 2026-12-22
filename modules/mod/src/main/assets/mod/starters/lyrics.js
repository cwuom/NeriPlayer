/**
 * @neri 1
 * @id starter.lyrics
 * @name 改写歌词
 * @name:en Rewrite lyrics
 * @description 歌词显示之前先改一遍，比如去掉广告、替换文字
 * @description:en Changes lyrics before they are shown, for example to drop ads or replace words
 * @color #B066C9
 * @icon M4 5H20V7H4ZM7 9.500H17V11.500H7ZM4 14H20V16H4ZM8 18.500H16V20.500H8Z
 * @permission lyrics.modify
 * @result 歌词里的广告和制作人员不见了，换一首歌就能看到
 * @result:en Ads and credits disappear from the lyrics. Change the song to see it
 * @needs 想去掉或替换的文字，写成几个例子
 * @needs:en A few examples of the text you want to remove or replace
 */

//zh lyric 是 LRC 文本，每行像 [01:02.30]歌词。kind 是 original、translation 或 romanization
//en lyric is LRC text with lines like [01:02.30]words. kind is original, translation or romanization
neri.hook('lyrics.load', ({ song, kind, lyric }) => {
  //zh TODO: 换成你要去掉的内容
  //en TODO: change what is removed
  const lines = lyric.split('\n').filter((line) => !line.includes('{{纯属广告|advertisement}}'))
  const result = lines.join('\n')
  //zh 返回 undefined 表示不改
  //en Returning undefined leaves the lyrics alone
  return result === lyric ? undefined : result
})
