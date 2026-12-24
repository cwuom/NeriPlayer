const MAX_NOTES = 100

//zh storage 存在手机上，关掉应用也还在，卸载模组时一起删掉
//en storage is kept on the phone, also when the app is closed. It is deleted together with the mod
export const readNotes = async () => (await neri.storage.get('notes')) ?? []

export async function addNote(text) {
  const title = text.trim()
  if (!title) return
  const others = (await readNotes()).filter((note) => note !== title)
  await neri.storage.set('notes', [title, ...others].slice(0, MAX_NOTES))
}

export async function removeNote(title) {
  await neri.storage.set('notes', (await readNotes()).filter((note) => note !== title))
}
