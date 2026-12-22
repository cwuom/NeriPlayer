/**
 * @neri 1
 * @id starter.background
 * @name 动态背景
 * @name:en Player background
 * @description 调整播放页背景的速度、颜色和跟随节奏的程度
 * @description:en Tunes the speed, the colors and the beat response of the player background
 * @color #8C6BE0
 * @icon M12 3C16 7.500 18 10.500 18 14A6 6 0 0 1 6 14C6 10.500 8 7.500 12 3Z
 * @permission ui.background
 * @setting {"key":"speed","type":"slider","title":"速度","title:en":"Speed","min":0,"max":3,"step":0.1,"default":1}
 * @setting {"key":"warm","type":"switch","title":"暖色","title:en":"Warm colors","default":false}
 * @result 播放页的背景换了颜色，流动得更慢
 * @result:en The player background gets new colors and moves more slowly
 * @needs 几个喜欢的颜色，写成 #RRGGBB
 * @needs:en A few colors you like, written as #RRGGBB
 */

function apply() {
  neri.ui.background({
    speed: neri.settings.get('speed'),
    //zh TODO: 换成你喜欢的颜色，最多 5 个。不写 colors 时从封面取色
    //en TODO: pick your colors, up to 5. Without colors they come from the cover
    ...(neri.settings.get('warm') ? { colors: ['#FF8A5B', '#FFC36B', '#C94F7C'] } : {}),
    saturation: 0.1,
  })
}

apply()
//zh 用户改了设置，应用会叫醒脚本重新登记
//en When a setting changes the app wakes the script to declare it again
neri.settings.onChange(apply)
