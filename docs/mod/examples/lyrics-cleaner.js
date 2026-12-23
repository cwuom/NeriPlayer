/**
 * @neri 1
 * @id com.example.lyrics-cleaner
 * @name 歌词整理
 * @version 1.0.0
 * @author NeriPlayer
 * @description 去掉歌词里的制作人员名单，可以屏蔽指定的词
 * @permission lyrics.modify
 * @setting {"key":"credits","type":"switch","title":"去掉制作人员名单","default":true}
 * @setting {"key":"mask","type":"text","title":"屏蔽的词","description":"多个词用空格分开，会替换成 ♪","default":""}
 */

// 钩子的写法：收到歌词，返回新的歌词；不想改时返回 undefined。
// 钩子每次加载歌词都会执行，这里全部是文本处理，不联网，也不存东西。

const TIME = /^(?:\[[^\]]*\])+/
const CREDIT = /^(?:作词|作詞|作曲|编曲|編曲|制作人|製作人|混音|母带|母帶|录音|錄音|和声|和聲|监制|監製|出品|发行|發行|吉他|贝斯|鼓|弦乐|lyrics|composed|arranged|produced|mixed|mastered)[^:：]{0,12}[:：]/i

const escape = (word) => word.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')

neri.hook('lyrics.load', ({ lyric }) => {
  let lines = lyric.split('\n')
  if (neri.settings.get('credits')) {
    // 名单只在开头出现，遇到第一句真正的歌词就停，避免误删歌词里带冒号的句子
    const start = lines.findIndex((line) => {
      const words = line.replace(TIME, '').trim()
      return TIME.test(line) && words !== '' && !CREDIT.test(words)
    })
    if (start > 0) lines = lines.filter((line, index) => index >= start || !CREDIT.test(line.replace(TIME, '').trim()))
  }
  const words = String(neri.settings.get('mask') ?? '').split(/\s+/).filter(Boolean).map(escape)
  if (words.length > 0) {
    const pattern = new RegExp(words.join('|'), 'gi')
    lines = lines.map((line) => {
      // 时间标签里也有数字，只换后面的歌词
      const time = TIME.exec(line)?.[0] ?? ''
      return time + line.slice(time.length).replace(pattern, '♪')
    })
  }
  const result = lines.join('\n')
  return result === lyric ? undefined : result
})
