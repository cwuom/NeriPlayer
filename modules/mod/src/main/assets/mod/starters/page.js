/**
 * @neri 1
 * @id starter.page
 * @name 自己的页面
 * @name:en Page of your own
 * @description 加一个页面，在媒体库的顶栏放一个按钮打开它
 * @description:en Adds a page and a button in the title bar of Library that opens it
 * @color #5B8DEF
 * @icon M4 4H20V8H4ZM4 10H11V20H4ZM13 10H20V20H13Z
 * @permission ui.page
 * @permission ui.bar
 * @permission storage
 * @result 媒体库右上角多一个按钮，点了打开你的页面，里面能写内容、放开关和列表
 * @result:en A new button at the top right of Library that opens your page, with text, a switch and a list
 */

const ICON = 'M4 4H20V8H4ZM4 10H11V20H4ZM13 10H20V20H13Z'

neri.ui.page({
  id: 'main',
  //zh TODO: 换成你的标题
  //en TODO: change the title
  title: '{{我的页面|My page}}',
  icon: ICON,
  //zh 打开页面和下拉刷新时运行，返回的内容由应用来画。输入 { type: '' } 可以看到全部种类
  //en Runs when the page opens and on pull to refresh. The app draws what it returns. Type { type: '' } to see every kind
  load: async (params, page) => {
    const notes = (await neri.storage.get('notes')) ?? []
    return [
      //zh TODO: 换成你的内容
      //en TODO: put your own content here
      { type: 'heading', text: '{{想听的歌|Songs to look for}}', detail: '{{写下来，免得忘了|Write them down}}' },
      {
        type: 'input',
        id: 'note',
        placeholder: '{{歌名|Title}}',
        value: '',
        onSubmit: async (value) => {
          if (!value.trim()) return
          await neri.storage.set('notes', [value.trim(), ...notes].slice(0, 100))
          await page.refresh()
        },
      },
      //zh 条件 && 内容块：条件不成立时这一块不显示
      //en condition && block: the block is left out when the condition is false
      !notes.length && { type: 'empty', title: '{{还没有写|Nothing yet}}', detail: '{{输入歌名，按键盘上的完成|Enter a title and press Done}}' },
      {
        type: 'list',
        items: notes.map((title) => ({
          id: title,
          title,
          detail: '{{点一下去掉|Tap to remove}}',
          onClick: async () => {
            await neri.storage.set('notes', notes.filter((other) => other !== title))
            await page.refresh()
          },
        })),
      },
    ]
  },
})

//zh place 也可以是 home.top 或 explore.top；想做成一个标签就用 neri.ui.tab
//en place can also be home.top or explore.top. Use neri.ui.tab to show the page as a tab
neri.ui.button({ id: 'main', place: 'library.top', title: '{{我的页面|My page}}', icon: ICON, page: 'main' })
