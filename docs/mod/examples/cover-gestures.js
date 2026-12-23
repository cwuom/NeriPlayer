/**
 * @neri 1
 * @id com.example.cover-gestures
 * @name 封面手势
 * @name:en Cover gestures
 * @version 1.1.0
 * @author NeriPlayer
 * @description 左右拖动封面切歌，长按封面全屏查看，双击歌词暂停
 * @description:en Drag the cover to change songs, long-press it to see it in full screen, double-tap the lyrics to pause
 * @permission ui.gesture
 * @permission player.control
 * @permission ui.effect
 * @setting {"key":"style","type":"select","title":"切歌的动效","title:en":"How the cover moves","default":"slide","options":[{"value":"slide","title":"平移","title:en":"Slide"},{"value":"cards","title":"拨卡片","title:en":"Cards"},{"value":"stack","title":"叠卡片","title:en":"Pile"},{"value":"cube","title":"立方体","title:en":"Cube"},{"value":"flip","title":"翻面","title:en":"Flip"},{"value":"flow","title":"立在两旁","title:en":"Cover flow"},{"value":"zoom","title":"由远到近","title:en":"Zoom"},{"value":"fade","title":"淡入淡出","title:en":"Fade"},{"value":"toss","title":"抛出去","title:en":"Toss"}]}
 * @setting {"key":"always","type":"switch","title":"按按钮和自动切歌时也用","title:en":"Also for buttons and songs changing on their own","default":true}
 */

// 自己写的一种：往两边抛出去，越远转得越厉害。键是封面离中间几张远，左边自动是右边的镜像
const TOSS = {
  0.6: { x: 0.72, y: -0.05, rotate: 7 },
  1: { x: 1.25, y: 0.12, rotate: 16, scale: 0.9, alpha: 0 },
}

// 每一帧都由应用照着这张表来画，拖动和切歌时这个脚本不用运行
const move = () => {
  const style = neri.settings.get('style')
  neri.ui.coverMotion({ ...(style === 'toss' ? { poses: TOSS, damping: 0.8 } : { style }), always: neri.settings.get('always') })
}
move()
neri.settings.onChange(move)

// 封面跟着手指走、滑出去和弹回来都由应用来画，这里只在松手以后决定换到哪一首
neri.gesture({
  area: 'cover',
  kind: 'drag',
  onGesture: ({ direction }) => direction === 'next' ? neri.player.next() : neri.player.previous(),
})

// 应用自己长按封面也会打开大图，这里写出来是为了示范怎样接手，换成别的操作也一样
neri.gesture({
  area: 'cover',
  kind: 'longPress',
  replace: true,
  onGesture: () => neri.ui.show('cover'),
})

neri.gesture({
  area: 'lyrics',
  kind: 'doubleTap',
  replace: true,
  onGesture: () => neri.player.toggle(),
})
