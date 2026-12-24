import moods from '../data/moods.json'
import { keep, readDiary, remove } from './diary.js'

const nameOf = (mood) => neri.t(`moods.${mood.key}`)

/**
 * 四张卡片。open 由应用直接打开，不用等脚本
 * @returns {Promise<Neri.PageContent>}
 */
export async function overviewPage() {
  const diary = await readDiary()
  return [
    { type: 'text', style: 'caption', text: neri.t('overview.hint') },
    {
      type: 'covers',
      grid: true,
      shape: 'wide',
      items: moods.map((mood) => ({
        id: mood.key,
        title: nameOf(mood),
        detail: neri.t('overview.songs', { count: (diary[mood.key] ?? []).length }),
        coverUrl: mood.picture,
        open: { page: 'mood', params: { mood: mood.key } },
      })),
    },
  ]
}

/** @returns {Promise<Neri.PageContent>} */
export async function moodPage(params, page) {
  // 从模组详情里打开时没有参数
  const mood = moods.find(({ key }) => key === params.mood) ?? moods[0]
  const songs = (await readDiary())[mood.key] ?? []
  const { song } = await neri.player.current()
  const change = (action) => async () => {
    await action()
    await page.refresh()
  }
  return {
    title: nameOf(mood),
    blocks: [
      { type: 'image', url: mood.picture, ratio: 1.6, caption: neri.t(`lines.${mood.key}`) },
      {
        type: 'button',
        style: 'primary',
        title: song ? neri.t('keep.song', { title: song.title }) : neri.t('keep.nothing'),
        enabled: song != null,
        onClick: change(() => keep(mood.key, song)),
      },
      !songs.length && { type: 'empty', title: neri.t('empty.title'), detail: neri.t('empty.detail') },
      songs.length > 0 && [
        { type: 'songs', items: songs },
        { type: 'button', style: 'text', title: neri.t('undo', { title: songs[0].title }), onClick: change(() => remove(mood.key)) },
      ],
    ],
  }
}
