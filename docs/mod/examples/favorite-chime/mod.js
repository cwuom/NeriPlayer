/**
 * @neri 1
 * @id com.example.favorite-chime
 * @name %name%
 * @version 1.0.0
 * @author NeriPlayer
 * @description %description%
 * @color #C98A2B
 * @icon M12 2A2 2 0 0 0 10 4V4.7A6 6 0 0 0 6 10.4V15L4 17V18H20V17L18 15V10.4A6 6 0 0 0 14 4.7V4A2 2 0 0 0 12 2ZM10 19.5A2 2 0 0 0 14 19.5Z
 * @permission library.read
 * @permission ui.sound
 * @permission ui.menu
 * @setting {"key":"sound","type":"select","title":"%sound%","default":"bell","options":[{"value":"bell","title":"%bell%"},{"value":"wood","title":"%wood%"},{"value":"drop","title":"%drop%"}]}
 * @setting {"key":"volume","type":"slider","title":"%volume%","min":0.1,"max":1,"step":0.1,"default":0.6}
 */

// 三个声音放在 assets/ 里，加一个就是放进一个文件，再到清单的 options 里加一项。
// 手机静音时 neri.ui.sound 自己不会响，不用在这里判断。

const chime = () => neri.ui.sound(`assets/${neri.settings.get('sound')}.ogg`, { volume: neri.settings.get('volume') })

neri.on('library.favorite', ({ favorite }) => {
  if (favorite) return chime()
})

neri.menu({ id: 'try', title: neri.t('try'), onClick: chime })
