/**
 * @neri 1
 * @id com.example.search-filter
 * @name 搜索过滤
 * @version 1.0.0
 * @author NeriPlayer
 * @description 在搜索结果里隐藏翻唱、伴奏等版本，把原唱排到前面
 * @permission search.modify
 * @setting {"key":"hidden","type":"text","title":"隐藏包含这些词的结果","description":"多个词用空格分开。搜索时自己输入了这个词就不隐藏","default":"翻唱 伴奏 铃声 DJ版 纯音乐"}
 * @setting {"key":"shortest","type":"slider","title":"隐藏短于多少秒的结果","min":0,"max":120,"step":10,"default":60}
 */

// 这个钩子只能删除、排序和改写显示的文字，不能塞进原来没有的歌；要加歌请注册音源。

neri.hook('search.results', ({ query, items }) => {
  const asked = query.toLowerCase()
  const hidden = String(neri.settings.get('hidden') ?? '').toLowerCase().split(/\s+/)
    .filter((word) => word && !asked.includes(word))
  const shortest = Number(neri.settings.get('shortest')) * 1000
  const kept = items.filter((song) => {
    // 有些平台的搜索结果不带时长，时长为 0 时不能当成短歌删掉
    if (song.durationMs > 0 && song.durationMs < shortest) return false
    const label = `${song.title} ${song.album}`.toLowerCase()
    return !hidden.some((word) => label.includes(word))
  })
  // 全部被隐藏时保留原样，空白的结果页只会让人以为搜索坏了
  return kept.length > 0 ? kept : undefined
})
