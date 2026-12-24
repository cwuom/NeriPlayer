/**
 * @neri 1
 * @id com.example.archive-shelves
 * @name %name%
 * @version 1.0.0
 * @author NeriPlayer
 * @description %description%
 * @homepage https://archive.org/details/audio
 * @color #B5793A
 * @icon M4 4H7V17H4ZM8.500 4H11.500V17H8.500ZM13 5.500L15.800 4.800L19 16.500L16.200 17.200ZM3 18.500H21V20.500H3Z
 * @permission source
 * @permission network archive.org *.archive.org
 * @setting {"key":"shelf","type":"select","title":"%search.where%","description":"%search.why%","default":"netlabels","options":[{"value":"netlabels","title":"%shelves.netlabels%"},{"value":"etree","title":"%shelves.etree%"},{"value":"georgeblood","title":"%shelves.georgeblood%"},{"value":"librivoxaudio","title":"%shelves.librivoxaudio%"}]}
 */

// 由几个文件组成的完整音源。这里只登记：应用要什么，就交给哪个函数，具体的活在 lib 里。
// 每个条目的授权不一样，请在条目页面查看。

import { findItems, openItem } from './lib/archive.js'
import { chooseFile } from './lib/formats.js'
import { playlistOf, songOfItem, songsOf } from './lib/items.js'
import shelves from './data/shelves.json'

const find = (key) => shelves.find((shelf) => shelf.key === key) ?? shelves[0]

neri.source({
  name: neri.mod.name,
  qualities: ['standard', 'high', 'lossless'],

  /** 搜索到的是条目，一个条目是一张专辑，先拿它的第一首代表 */
  async search(words, page) {
    const { items, hasMore } = await findItems(find(neri.settings.get('shelf')).query, { words, page })
    return { items: items.map(songOfItem), hasMore }
  },

  /** 每个架子是探索页上的一排。有一个取不到时，别的照样显示 */
  async explore() {
    const rows = await Promise.allSettled(shelves.map((shelf) => findItems(shelf.query)))
    if (rows.every((row) => row.status === 'rejected')) throw rows[0].reason
    return shelves.flatMap(({ key }, index) => {
      const row = rows[index]
      return row.status === 'fulfilled' ? [{ title: neri.t(`shelves.${key}`), type: 'playlists', items: row.value.items.map(playlistOf) }] : []
    })
  },

  playlist: async (id) => songsOf(await openItem(id)),

  async url(song, quality) {
    const [id, ...rest] = song.id.split('/')
    return chooseFile(await openItem(id), rest.join('/'), quality)
  },
})
