import { addNote, readNotes, removeNote } from './notes.js'

//zh 页面从上到下的内容。输入 { type: '' } 可以看到全部种类
//en The page from top to bottom. Type { type: '' } to see every kind
/** @returns {Promise<Neri.PageContent>} */
export async function blocks(page) {
  const notes = await readNotes()

  //zh 改完记录以后重新画一遍
  //en Draws the page again after the notes changed
  const redraw = (change) => async (value) => {
    await change(value)
    await page.refresh()
  }

  return [
    //zh TODO: 换成你的内容
    //en TODO: put your own content here
    { type: 'heading', text: neri.t('notes.title'), detail: neri.t('notes.detail') },
    { type: 'input', id: 'note', placeholder: neri.t('notes.placeholder'), value: '', onSubmit: redraw(addNote) },
    //zh 条件 && 内容块：条件不成立时这一块不显示
    //en condition && block: the block is left out when the condition is false
    !notes.length && { type: 'empty', title: neri.t('empty.title'), detail: neri.t('empty.detail') },
    {
      type: 'list',
      items: notes.map((title) => ({ id: title, title, detail: neri.t('notes.remove'), onClick: redraw(() => removeNote(title)) })),
    },
  ]
}
