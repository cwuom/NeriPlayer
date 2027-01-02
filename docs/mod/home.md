[English](./home_EN.md) | [中文](./home.md)

# 接管首页

模组可以把首页整个换成自己的一页，也可以留着应用自己的首页，只调整各部分的先后、藏起其中几个。

权限是 `ui.home`。它单独算一项，因为首页是用户打开应用最先看到的地方。换成自己的页面还要有 `ui.page`。

- [1. 换成自己的页面](#1-换成自己的页面)
- [2. 只调整应用自己的首页](#2-只调整应用自己的首页)
- [3. 首页有哪些部分](#3-首页有哪些部分)
- [4. 用户怎样换回去](#4-用户怎样换回去)
- [5. 打开应用时马上看得到](#5-打开应用时马上看得到)
- [6. 限制](#6-限制)

## 1. 换成自己的页面

```js
/**
 * @neri 1
 * @id com.example.front
 * @name 我的首页
 * @version 1.0.0
 * @permission ui.home
 * @permission ui.page
 * @permission history.read
 */
neri.ui.page({
  id: 'front',
  title: '我的首页',
  load: async () => {
    const { items } = await neri.history.songs({ sort: 'recent', limit: 20 })
    return [
      { type: 'heading', text: '接着听' },
      { type: 'songs', items: items.map(({ song }) => song) },
    ]
  },
})

neri.ui.home({ page: 'front' })
```

页面的写法和[别的页面](./pages.md)完全一样，也可以带 `params`。想和应用自己的首页一样整齐，页面写 `inset: 24`，分区标题用能点的 `heading`，歌曲用 `paged: true`。只写页面的 `id` 也行：`neri.ui.home('front')`。

标题栏、边距、下拉刷新、平板上的宽度和两种界面风格都跟应用自己的首页一样，不用你管：

- 标题是页面的 `title`，页面的 `actions` 放在右边。各个模组放在 `home.top` 的按钮也还在。
- 下拉或者点菜单里的“刷新”会重新运行 `load`。再点一次“首页”标签会回到顶部。
- 首页没有上一页，`page.close()` 在这里什么也不做。
- 应用自己的首页这时不载入，也不联网。

## 2. 只调整应用自己的首页

```js
neri.ui.home({
  order: ['continue', 'radar'],   // 先放这几个，没写到的按原来的先后跟在后面
  hidden: ['bilibili'],           // 不显示这几个
})
```

不需要 `ui.page`。编号来自[下一节](#3-首页有哪些部分)，现在的首页没有的编号会被忽略，所以可以把两个地区的写在一起。

- 用户自己关掉的部分不会因为写在 `order` 里就又出现。
- 不能把首页藏空。`hidden` 包含了用户开着的全部部分时，应用一个也不藏，并写进模组的日志。
- 先后变化时应用会让各部分滑到新的位置。

`neri.ui.home(null)` 把首页还回去。

## 3. 首页有哪些部分

```js
const sections = await neri.ui.homeSections()
// [{ id: 'continue', title: '继续播放', visible: true }, { id: 'radar', title: '…', visible: false }, …]
```

按用户排好的先后，关掉的也在里面，`visible` 是 `false`。`title` 是设置里显示的名字，跟着应用的语言走。音源模组放在首页的部分也在里面，编号以 `mod:` 开头。

| 编号 | 是什么 | 在哪种首页里 |
|---|---|---|
| `continue` | 继续播放 | 都有 |
| `radar` | 雷达 | 中国大陆 |
| `trending` | 热力与榜单 | 中国大陆 |
| `recommended` | 推荐歌单 | 中国大陆 |
| `podcast` | 网易云播客 | 中国大陆 |
| `bilibili` | 哔哩哔哩音乐 | 中国大陆 |
| `spotlight` | 今日精选 | 其他地区 |
| `feed` | 为你推荐 | 其他地区 |

以后可能会多出别的编号，写法不用跟着改。

## 4. 用户怎样换回去

首页是用户的，应用保证他随时能换回去：

- 换成你的页面以后，右上角一直有你的模组图标。点一下就看得到首页来自哪个模组，再点一下就换回应用自己的首页。这个按钮由应用来画，去不掉。
- **设置 → 首页与媒体库** 里写着首页现在归哪个模组，也能在那里换回去。换成你的页面时，平时的首页设置是灰的，存着的内容不变；你的 `@setting` 会列在下面，用户不用再去找。
- 页面第一次就载入失败时，应用显示原因，下面是“重试”和“用回应用自己的首页”。
- 模组关掉、卸载、出错停用、收回权限，或者新版本里没有这一页时，应用自己的首页当场回来。

几个模组都想要首页时，先得到许可的那个用，用户在设置里换。用户换回去以后，再调用 `neri.ui.home` 也不会重新拿到首页，要等他自己在设置里选。

## 5. 打开应用时马上看得到

应用记着你的页面最后画出来的样子。下次打开应用时先画它，脚本启动、`load` 完成以后再换上新的，所以首页不会因为模组变慢。

- 记下来的是开头 16 块，太长的不记。
- 函数记不下来。脚本还没准备好时点到按钮，应用会先重新载入这一页。写 `open` 的不受影响，点了马上打开。
- 要把 `neri.ui.home` 写在脚本最外层，不要放在异步操作后面，不然每次启动脚本时首页都会先变回去。
- 没有网时 `load` 照样会运行。联网失败就返回存起来的内容，或者写一句说明，不要让整页打不开。

## 6. 限制

| 项目 | 限制 |
|---|---|
| 同时管首页的模组 | 1 个 |
| 页面的内容 | 和[别的页面](./pages.md#10-限制)一样 |
| `homeSections` | 要有 `ui.home` |
| 旧版本的应用 | 先用 `neri.has('ui.home')` 看看有没有 |

两个完整的示例：[my-home.js](https://github.com/cwuom/NeriPlayer-Core/blob/77f7e39593b46e907be76b43606bf61ab9ebddc0/mod/examples/my-home.js) 用自己的一页换掉首页，[home-order.js](https://github.com/cwuom/NeriPlayer-Core/blob/77f7e39593b46e907be76b43606bf61ab9ebddc0/mod/examples/home-order.js) 按时间调整应用自己的首页。
