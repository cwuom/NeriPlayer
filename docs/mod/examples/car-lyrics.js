/**
 * @neri 1
 * @id com.example.car-lyrics
 * @name 车载歌词
 * @name:en Lyrics in the car
 * @version 1.0.0
 * @author NeriPlayer
 * @description 接上蓝牙时，在车机、手表和锁屏上显示正在唱的一句
 * @description:en Shows the line being sung on car displays, watches and the lock screen while Bluetooth is connected
 * @permission metadata.modify
 * @setting {"key":"translation","type":"switch","title":"有翻译时显示翻译","title:en":"Prefer the translation","default":false}
 */

neri.hook('notification.text', ({ song, line, translation, output }) => {
  // 间奏和没有歌词的歌照原来的显示
  if (output !== 'bluetooth' || !line) return undefined
  const text = neri.settings.get('translation') && translation ? translation : line
  return { title: text, subtitle: `${song.title} - ${song.artist}` }
})
