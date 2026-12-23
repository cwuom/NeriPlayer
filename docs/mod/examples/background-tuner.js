/**
 * @neri 1
 * @id com.example.background-tuner
 * @name 动态背景调色
 * @version 1.0.0
 * @author NeriPlayer
 * @description 调整播放页动态背景的速度、跟随节奏的强弱、浓淡和颜色
 * @permission ui.background
 * @setting {"key":"palette","type":"select","title":"颜色","default":"cover","options":[{"value":"cover","title":"跟随封面"},{"value":"sunset","title":"日落"},{"value":"ocean","title":"海面"},{"value":"forest","title":"森林"},{"value":"night","title":"夜空"}]}
 * @setting {"key":"speed","type":"slider","title":"流动速度","min":0,"max":3,"step":0.1,"default":1}
 * @setting {"key":"reactivity","type":"slider","title":"跟随节奏","description":"0 表示完全不跟随","min":0,"max":3,"step":0.1,"default":1}
 * @setting {"key":"saturation","type":"slider","title":"鲜艳程度","min":-0.5,"max":0.5,"step":0.05,"default":0}
 */

// 只调整内置背景的参数，不带自己的着色器，几乎没有额外开销，所有系统版本都能用。
// 安装时声明一次就会存进应用，之后每次启动直接生效，不需要重新运行脚本。

const PALETTES = {
  sunset: ['#FF7E5F', '#FEB47B', '#D76D77', '#3A1C71'],
  ocean: ['#2193B0', '#6DD5ED', '#1B4F72', '#A3E4D7'],
  forest: ['#134E5E', '#71B280', '#3B5323', '#C5E1A5'],
  night: ['#0F2027', '#203A43', '#2C5364', '#4B3F72'],
}

function apply() {
  neri.ui.background({
    speed: neri.settings.get('speed'),
    reactivity: neri.settings.get('reactivity'),
    saturation: neri.settings.get('saturation'),
    colors: PALETTES[neri.settings.get('palette')],
  })
}

apply()
// 订阅后，用户拖动滑块时应用会叫醒模组重新声明
neri.settings.onChange(apply)
