/**
 * @neri 1
 * @id com.example.cover-gestures
 * @name 封面手势
 * @name:en Cover gestures
 * @version 1.0.0
 * @author NeriPlayer
 * @description 左右拖动封面切歌，长按封面全屏查看，双击歌词暂停
 * @description:en Drag the cover to change songs, long-press it to see it in full screen, double-tap the lyrics to pause
 * @permission ui.gesture
 * @permission player.control
 */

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
