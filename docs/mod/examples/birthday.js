/**
 * @neri 1
 * @id com.example.birthday
 * @name 生日
 * @name:en Birthday
 * @version 1.0.0
 * @author NeriPlayer
 * @description 生日那天，首页图标和标题换上蛋糕，问候语也跟着变
 * @description:en A cake on the home icon and title on your birthday, with a matching greeting
 * @color #F0588A
 * @icon M12 2.5C13.300 4 14 5 14 6A2 2 0 0 1 10 6C10 5 10.700 4 12 2.500ZM11 9H13V11H18A2 2 0 0 1 20 13V20.500H4V13A2 2 0 0 1 6 11H11Z
 * @permission ui.icon
 * @permission ui.text
 * @setting {"key":"month","type":"slider","title":"月","title:en":"Month","min":1,"max":12,"step":1,"default":1}
 * @setting {"key":"day","type":"slider","title":"日","title:en":"Day","min":1,"max":31,"step":1,"default":1}
 * @setting {"key":"name","type":"text","title":"怎么称呼你","title:en":"Your name","default":""}
 */

// 演示图标、界面文字和按日期生效的外观。
// 日期交给应用判断：平时这个脚本完全不运行，到了那天应用自己换上，第二天换回去。

// 图标画在 24×24 的画布上。主体轮廓不写 color，会跟着浅色、深色主题走；只给点缀上色。
const HOUSE = 'M3.8 10.6L12 3.8L20.2 10.6V18.4A1.8 1.8 0 0 1 18.4 20.2H5.6A1.8 1.8 0 0 1 3.8 18.4Z'

// 蛋糕以原点为中心，用 x、y、scale 放到需要的位置，一份图案可以用在好几个地方
const CAKE = [
  { path: 'M-4 0A1.2 1.2 0 0 1 -2.8 -1.2H2.8A1.2 1.2 0 0 1 4 0V3.6H-4Z', color: '#F0588A' },
  { path: 'M-4 .9C-3 2 -2 2 -1.3 .9C-.6 2 .6 2 1.3 .9C2 2 3 2 4 .9V-.1H-4Z', color: '#FFE3B0' },
  { path: 'M0 -1.4V-3', color: '#4B9BEF', stroke: 0.9 },
  { path: 'M0 -5.2C.8 -4.4 .9 -3.9 .7 -3.5A.75 .75 0 0 1 -.7 -3.5C-.9 -3.9 -.8 -4.400 0 -5.200Z', color: '#F4B63C' },
]
const place = (x, y, scale) => CAKE.map((layer) => ({ ...layer, x, y, scale }))

function apply() {
  const name = neri.settings.get('name')
  const two = (value) => String(value).padStart(2, '0')
  const date = `${two(neri.settings.get('month'))}-${two(neri.settings.get('day'))}`
  const greet = (text) => Object.fromEntries(
    ['morning', 'noon', 'afternoon', 'evening'].map((time) => [`home_greeting_${time}`, text]))
  neri.ui.schedule([{
    // 不写年份表示每年都算
    dates: [date],
    icons: {
      'nav.home': [{ path: HOUSE, stroke: 1.6 }, ...place(12, 14.4, 0.85)],
      'home.title': place(12, 13, 2),
    },
    texts: {
      '*': greet(name ? `Happy birthday, ${name}` : 'Happy birthday'),
      zh: greet(name ? `${name}，生日快乐` : '生日快乐'),
    },
  }])
}

apply()
// 用户改了日期或称呼，应用会叫醒脚本重新安排
neri.settings.onChange(apply)
