/**
 * @neri 1
 * @id com.example.custom-text
 * @name 界面文字
 * @version 1.0.0
 * @author NeriPlayer
 * @description 把几处界面文字换成更口语的说法
 * @permission ui.text
 */

// 左边是文字在应用里的名字，可以在源码 modules/common/src/main/res/values/ 和 app/src/main/res/values/ 里查到。
// 语言写 zh、en 这样的主语言，或 zh-TW 这样的完整标签，* 表示所有语言。
//
// 名字对不上、占位符（%1$s、%d）和原文不一致的条目会被忽略，那一处显示应用原来的文字，
// 所以应用改版以后最多是某一条恢复原样，不会出错。

neri.ui.text('zh', {
  library_title: '我的收藏',
  library_recent_played: '刚刚听过',
  library_create_playlist_default: '还没起名的歌单',
})

neri.ui.text('en', {
  library_title: 'My shelf',
  library_recent_played: 'Just played',
})
