/**
 * @neri 1
 * @id starter.theme
 * @name 主题色
 * @name:en Theme color
 * @description 给整个应用换一种颜色，白天和晚上可以不一样
 * @description:en Gives the whole app another color, one for the day and one for the night
 * @color #B65C7E
 * @icon M12 3C7 3 3 7 3 12S7 21 12 21C13.400 21 14.200 19.900 13.800 18.700C13.400 17.400 14.200 16.200 15.600 16.200H17.600C19.500 16.200 21 14.700 21 12.800C21 7.400 17 3 12 3ZM7.500 13A1.500 1.500 0 1 1 7.500 10A1.500 1.500 0 1 1 7.500 13ZM12 8.500A1.500 1.500 0 1 1 12 5.500A1.500 1.500 0 1 1 12 8.500ZM16.500 11.500A1.500 1.500 0 1 1 16.500 8.500A1.500 1.500 0 1 1 16.500 11.500Z
 * @permission ui.theme
 * @setting {"key":"cover","type":"switch","title":"播放时跟随封面","title:en":"Follow the cover while playing","default":true}
 * @result 按钮、开关和播放页的颜色一起变，停用模组就恢复
 * @result:en Buttons, switches and the player change color together, until the mod is turned off
 */

//zh TODO: 换成你喜欢的两种颜色，写成 #RRGGBB
//en TODO: change the two colors, written as #RRGGBB
const DAY = '#B65C7E'
const NIGHT = '#5C6BB6'

function apply() {
  const hour = new Date().getHours()
  neri.ui.theme({ color: hour >= 7 && hour < 19 ? DAY : NIGHT, followCover: neri.settings.get('cover') })
}

apply()
neri.settings.onChange(apply)
