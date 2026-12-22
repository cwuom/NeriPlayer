/**
 * @neri 1
 * @id com.example.safe-template
 * @name 安全模板
 * @version 1.0.0
 * @author 你的名字
 * @description 从这里开始写你的模组
 * @homepage https://example.com/my-mod
 * @permission ui.menu
 * @permission ui.toast
 * @permission storage
 * @setting {"key":"enabled","type":"switch","title":"启用","description":"关闭后菜单里的操作什么也不做","default":true}
 */

// 安全模板：复制这个文件，改掉上面的 @id、@name、@author，再把你的功能写进“你的功能”一节。
//
// 权限写法
//   - 只写真正用到的权限。上面这几项用不到就删掉，用户会看到每一项
//   - 联网时写明主机：@permission network api.example.com *.cdn.example.com
//     不要写 @permission network *，它会按高风险提示，用户多半会拒绝
//   - 可有可无的功能，用下面的 optional() 处理用户没有允许的情况
//
// 不要做的事
//   - 不要把账号、密码、token 写进脚本或打进日志，登录请用 neri.source 的 login
//   - 不要把歌曲信息发给与功能无关的服务器
//   - 不要在脚本最外层联网，安装和每次启动都会执行到那里

// ---------- 通用工具，可以原样保留 ----------

/** 只在权限没有给的时候返回 fallback，其他错误照常抛出，免得把真正的问题藏起来 */
async function optional(action, fallback = undefined) {
  try {
    return await action()
  } catch (error) {
    if (!String(error.code ?? '').startsWith('denied:')) throw error
    console.warn(`跳过：没有 ${error.code.slice(7)} 权限`)
    return fallback
  }
}

/** 请求 JSON。状态码不对、返回的不是 JSON 都当作失败，错误信息里不带网址参数，避免泄露 token */
async function getJson(url, options = {}) {
  const response = await neri.http.fetch(url, { timeout: 10000, ...options })
  const place = String(url).split('?')[0]
  if (!response.ok) throw new Error(`${place} 返回 ${response.status}`)
  try {
    return response.json()
  } catch {
    throw new Error(`${place} 返回的不是 JSON`)
  }
}

/** 服务器返回的内容不可信，用之前先确认类型和长度 */
const text = (value, limit = 200) => (typeof value === 'string' ? value.slice(0, limit) : '')

/** 拼进网址的内容一律先编码 */
const query = (values) =>
  Object.entries(values).map(([key, value]) => `${encodeURIComponent(key)}=${encodeURIComponent(value)}`).join('&')

// ---------- 你的功能 ----------

neri.menu({
  id: 'remember',
  title: '记住这首歌',
  onClick: async (song) => {
    if (!neri.settings.get('enabled')) return
    const count = await optional(async () => {
      const saved = (await neri.storage.get('songs')) ?? []
      // 哔哩哔哩一个视频有好几个分 P 时编号相同，partId 不同
      const others = saved.filter((item) =>
        item.id !== song.id || item.source !== song.source || item.partId !== song.partId)
      // 只存需要的字段，并限制数量，存储空间一共 1 MB
      const next = [{ id: song.id, source: song.source, partId: song.partId, title: text(song.title) }, ...others].slice(0, 100)
      await neri.storage.set('songs', next)
      return next.length
    }, 0)
    await optional(() => neri.ui.toast(`已记住 ${count} 首歌`))
  },
})
