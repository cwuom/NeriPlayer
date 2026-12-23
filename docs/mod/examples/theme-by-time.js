/**
 * @neri 1
 * @id com.example.theme-by-time
 * @name 晨昏配色
 * @version 1.0.0
 * @author NeriPlayer
 * @description 早晨、白天、傍晚和夜里各用一种主题色，节日当天换成另一种
 * @color #C9704A
 * @icon M12 7A5 5 0 1 0 12 17A5 5 0 0 0 12 7ZM11 2H13V5H11ZM11 19H13V22H11ZM2 11H5V13H2ZM19 11H22V13H19Z
 * @permission ui.theme
 * @setting {"key":"cover","type":"switch","title":"播放时跟随封面","description":"还要在应用的外观设置里打开封面取色","default":true}
 */

// 从几点开始，用什么颜色
const HOURS = [
  [22, '#4A5A8C'],
  [17, '#C9704A'],
  [9, '#3F8F8B'],
  [5, '#D39A3C'],
  [0, '#4A5A8C'],
]

function apply() {
  const now = new Date()
  const [, color] = HOURS.find(([from]) => now.getHours() >= from)
  neri.ui.theme({ color, followCover: neri.settings.get('cover') })

  // 下一个整点再看一次。脚本闲置后会被关闭，那时用的是上次登记的颜色，下次启动会重新计算
  const next = (60 - now.getMinutes()) * 60_000
  clearTimeout(apply.timer)
  apply.timer = setTimeout(apply, next)
}

apply()
neri.settings.onChange(apply)

// 应用按日期自己挑选，到了那天不需要运行模组
neri.ui.schedule([{ dates: ['12-24', '12-25'], theme: { color: '#B23A3A' } }])
