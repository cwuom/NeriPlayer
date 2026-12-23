/**
 * @neri 1
 * @id com.example.beat-haptics
 * @name 跟着鼓点震
 * @name:en Feel the beat
 * @version 1.0.0
 * @author NeriPlayer
 * @description 手机跟着歌里的鼓点轻轻震，鼓越重震得越重
 * @description:en The phone vibrates with the drums, harder for harder ones
 * @color #D8576B
 * @icon stroke=1.8 M4 9A8 3 0 1 0 20 9A8 3 0 1 0 4 9V17A8 3 0 0 0 20 17V9M3 3L9 8M21 3L15 8
 * @permission audio.read
 * @permission ui.vibrate
 * @setting {"key":"strength","type":"slider","title":"轻重","min":0.2,"max":1,"step":0.1,"default":0.7}
 * @setting {"key":"from","type":"slider","title":"多重的鼓才震","min":0.2,"max":0.9,"step":0.1,"default":0.5}
 */

// 只要鼓点，不要频谱，所以段数写 1。应用退到后台或者暂停时不会再送，这里也就不会震。
// 一次很短，每分钟 180 拍也用不完 10 秒里 3 秒的份额。

let last = 0
neri.audio.listen({ bands: 1, fps: 30 }, ({ beat, positionMs }) => {
  if (beat < neri.settings.get('from') || Math.abs(positionMs - last) < 150) return
  last = positionMs
  return neri.ui.vibrate({ feel: beat > 0.8 ? 'heavy' : 'click', strength: neri.settings.get('strength') * beat })
})
