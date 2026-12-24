/**
 * @neri 1
 * @id starter.search
 * @name 整理搜索结果
 * @name:en Tidy search results
 * @description 过滤、排序各个平台的搜索结果
 * @description:en Filters and sorts the search results of every platform
 * @color #5B7FDB
 * @icon M10 3A7 7 0 1 0 14.200 15.600L19.300 20.700L20.700 19.300L15.600 14.200A7 7 0 0 0 10 3ZM10 5A5 5 0 1 1 10 15A5 5 0 0 1 10 5Z
 * @permission search.modify
 * @setting {"key":"words","type":"text","title":"不想看到的词","title:en":"Words to hide","description":"多个词用空格分开","description:en":"Separate words with spaces","default":"DJ Remix"}
 * @result 搜索结果按你的规则过滤和排序
 * @result:en Search results are filtered and sorted by your rule
 */

neri.hook('search.results', ({ query, items }) => {
  const words = String(neri.settings.get('words') ?? '').toLowerCase().split(/\s+/).filter(Boolean)
  //zh 搜索的内容里本来就有这个词时不过滤
  //en Words that are part of the search itself are not hidden
  const hidden = words.filter((word) => !query.toLowerCase().includes(word))
  //zh TODO: 换成你的规则。只能从 items 里挑选和排序，不能加入新的歌
  //en TODO: use your own rule. Pick from items and reorder them, new songs cannot be added
  return items.filter((song) => !hidden.some((word) => song.title.toLowerCase().includes(word)))
})
