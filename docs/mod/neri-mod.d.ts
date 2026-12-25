/**
 * NeriPlayer 模组接口，第 1 级
 *
 * 只用于编辑器补全和类型检查，不参与运行。和 docs/mod/tools/jsconfig.json 一起放在模组的文件夹里，打包和安装时会略过
 */

declare namespace Neri {
  /** 能力的名字，用 neri.has() 查询 */
  type Feature =
    | 'player.track' | 'player.state' | 'player.finished' | 'player.completed' | 'queue.changed' | 'lyrics.line' | 'lyrics.word'
    | 'audio.analysis' | 'library.changed' | 'library.favorite' | 'download.finished' | 'settings.changed'
    | 'player.error' | 'player.seeked' | 'player.mode' | 'player.quality' | 'output.changed' | 'volume.changed' | 'timer.changed'
    | 'network.changed' | 'power.changed' | 'app.visible' | 'app.theme'
    | 'playback.resolve' | 'lyrics.load' | 'search.results' | 'search.query' | 'player.beforePlay' | 'player.beforeNext'
    | 'queue.transform' | 'playlist.load' | 'recommend.results' | 'metadata.load' | 'cover.load' | 'download.before'
    | 'queue.ending' | 'player.recover' | 'playback.quality' | 'playback.limited' | 'history.record' | 'notification.text' | 'share.text' | 'download.tags'
    | 'source.search' | 'source.url' | 'source.lyric' | 'source.playlists' | 'source.playlist' | 'source.explore'
    | 'source.suggest' | 'source.exploreMore' | 'source.home' | 'source.artist' | 'source.artistItems' | 'source.album'
    | 'source.searchKinds' | 'source.tags' | 'songs.badges'
    | 'source.create' | 'source.add' | 'source.remove' | 'source.refused' | 'source.qualities' | 'source.login' | 'source.login.qr' | 'source.login.web'
    | 'source.like' | 'source.liked' | 'source.save' | 'source.savedAlbums' | 'source.savedArtists' | 'source.rename' | 'source.delete'
    | 'source.comments' | 'source.comment' | 'source.likeComment' | 'source.link' | 'source.open' | 'source.similar' | 'source.radio' | 'source.played'
    | 'account.update'
    | 'source.login.refresh' | 'account.renew' | 'platform' | 'songs.closest' | 'every' | 'menu' | 'ui.background' | 'ui.effect' | 'ui.text' | 'ui.icon' | 'ui.theme' | 'ui.coverMotion' | 'ui.schedule'
    | 'ui.toast' | 'ui.snackbar' | 'ui.dialog' | 'ui.dialog.blocks' | 'ui.sheet' | 'ui.progress' | 'ui.share' | 'http' | 'storage' | 'settings' | 'settings.button'
    | 'player.control' | 'player.queue' | 'player.radio' | 'player.lyrics' | 'audio.listen' | 'library' | 'crypto' | 'bytes' | 'zlib' | 'url' | 'server' | 'audio.chain'
    | 'audio.gain' | 'audio.peak' | 'audio.lowshelf' | 'audio.highshelf' | 'audio.lowpass' | 'audio.highpass' | 'audio.bandpass'
    | 'audio.notch' | 'audio.delay' | 'audio.chorus' | 'audio.reverb' | 'audio.compressor' | 'audio.limiter' | 'audio.saturation'
    | 'audio.tremolo' | 'audio.width' | 'audio.balance' | 'audio.pan' | 'audio.channels' | 'audio.crossfeed'
    | 'library.edit' | 'library.saved' | 'history' | 'downloads' | 'collect' | 'platform.collections'
    | 'permissions' | 'settings.request' | 'ui.vibrate' | 'ui.sound' | 'player.volume'
    | 'gesture' | 'ui.show'
    | 'ui.page' | 'ui.button' | 'ui.tab' | 'ui.tab.source' | 'ui.page.look' | 'source.add.sheet' | 'source.about.sheet' | 'ui.blocks'
    | 'ui.home' | 'ui.homeSections'
    | 'ui.card' | 'menu.targets'
    | 'packages' | 'assets' | 't'

  /** 写在清单里的 @permission */
  type Permission =
    | 'network' | 'network.lan' | 'storage' | 'source' | 'account' | 'player.read' | 'audio.read' | 'player.control'
    | 'playback.modify' | 'audio.effects' | 'lyrics.modify' | 'search.modify' | 'lists.modify' | 'metadata.modify' | 'downloads'
    | 'library.read' | 'library.write' | 'platform.read' | 'platform.write' | 'server' | 'server.lan'
    | 'ui.menu' | 'ui.toast' | 'ui.dialog' | 'ui.share' | 'ui.background' | 'ui.effect' | 'ui.icon' | 'ui.theme' | 'ui.text'
    | 'history.read' | 'downloads.read' | 'downloads.write'
    | 'ui.vibrate' | 'ui.sound' | 'player.volume'
    | 'device.state' | 'history.modify' | 'ui.gesture'
    | 'ui.page' | 'ui.bar'
    | 'ui.home'

  type Quality = 'standard' | 'high' | 'lossless' | 'hires'

  type Json = null | boolean | number | string | Json[] | { [key: string]: Json | undefined }

  /** 清单里的一条 @setting。button 没有值，点了以后运行 neri.settings.onClick 登记的函数 */
  interface Setting {
    key: string
    type: 'switch' | 'select' | 'slider' | 'text' | 'button'
    title: string
    description?: string
    default?: boolean | number | string
    /** select 使用 */
    options?: { value: string; title: string }[]
    /** slider 使用 */
    min?: number
    max?: number
    step?: number
  }

  /** 应用交给模组的歌曲 */
  interface Song {
    id: string
    /** 模组提供的歌曲是模组的 id；local 和 server 的 id 只是摘要，不能还原出路径或地址 */
    source: 'netease' | 'bilibili' | 'youtube' | 'local' | 'server' | (string & {})
    /** 哔哩哔哩多 P 视频的分 P 编号 */
    partId?: string
    title: string
    artist: string
    album: string
    durationMs: number
    coverUrl: string | null
  }

  /** 模组交给应用的歌曲 */
  interface SongInput {
    /** 会存进歌单，以后原样传回来，必须长期不变 */
    id: string | number
    title: string
    artist?: string | string[]
    /** 有编号的歌手能点开详情页。写了它就不用再写 artist */
    artists?: ArtistLink[]
    /** 写成 { id, title } 时能点开专辑页 */
    album?: string | { id: string | number; title: string }
    durationMs?: number
    /** 主机必须在联网名单里，否则不显示 */
    coverUrl?: string | null
    /** 歌名后面的小标签，最多 3 个。写什么由你决定 */
    badges?: BadgeInput[]
    /** 这首歌放不了时写上原因。它会变淡，点了显示这句话，也不会进播放队列 */
    disabled?: string | null
  }

  interface ArtistLink {
    id: string | number
    name: string
  }

  /** tone 是颜色，跟着用户的主题走 */
  type BadgeInput = string | { text: string; tone?: 'primary' | 'secondary' | 'tertiary' | 'error' }

  interface AlbumInput {
    id: string | number
    title: string
    artist?: string | string[]
    artists?: ArtistLink[]
    coverUrl?: string | null
    description?: string
    songCount?: number
    /** 发行时间，原样显示 */
    date?: string
    badges?: BadgeInput[]
  }

  interface ArtistInput {
    id: string | number
    name: string
    coverUrl?: string | null
    /** 名字下面的一行小字 */
    detail?: string
  }

  interface PlaylistInput {
    id: string | number
    title: string
    description?: string
    coverUrl?: string | null
    songCount?: number
    creator?: string
    playCount?: number
    /** 账号里有没有收藏它。应用里的收藏按钮看的是应用自己的收藏 */
    saved?: boolean
    /** false for a playlist of somebody else: the app then offers no adding or removing. Default true */
    editable?: boolean
    /** 同样文字的歌单在媒体库里排在一起，上面写着它 */
    group?: string
  }

  /** 每页从 1 开始，最多 1000 项 */
  type SavedPage<T> = T[] | { items: T[]; hasMore?: boolean }

  /** 说的是你的平台上的哪一个，id 是你给过的 */
  interface SourceTarget {
    type: 'song' | 'playlist' | 'album' | 'artist'
    id: string
    title: string
  }

  /** 文字原样显示，不认 HTML。图片的主机必须在联网名单里 */
  interface CommentInput {
    id: string | number
    author: string | { id?: string | number; name: string; avatarUrl?: string | null }
    text: string
    /** 毫秒 */
    time?: number
    likes?: number
    /** 用户自己点过赞 */
    liked?: boolean
    replyCount?: number
    /** 直接显示在下面的几条，最多 3 条 */
    replies?: CommentInput[]
    /** 回复的是谁、说了什么 */
    quote?: { author: string; text: string }
    images?: string[]
  }

  type CommentPage = CommentInput[] | { items: CommentInput[]; total?: number; hasMore?: boolean }

  /** 链接指的是什么，写其中一个 */
  type OpenedLink = { song: SongInput } | { playlist: PlaylistInput } | { album: AlbumInput } | { artist: ArtistInput }

  type SongPage = SongInput[] | { items: SongInput[]; hasMore?: boolean }

  type ListType = 'songs' | 'albums' | 'artists' | 'playlists'
  type ListItem = SongInput | AlbumInput | ArtistInput | PlaylistInput
  type ListPage = ListItem[] | { items: ListItem[]; hasMore?: boolean }

  /** 一种列表。只写 'albums' 这样的名字时用应用自己的标题；'title:en' 这样可以分语言写 */
  type ListKind = ListType | { id: string; title: string; type?: ListType; [localized: string]: unknown }

  /** 打开歌单和专辑时，除了歌还可以给出更完整的头部，没写的保持列表里的样子 */
  type PlaylistPage = SongInput[] | ({ items: SongInput[]; hasMore?: boolean } & Partial<PlaylistInput>)
  type AlbumPage = SongInput[] | ({ items: SongInput[]; hasMore?: boolean } & Partial<AlbumInput>)

  interface ArtistPage extends Partial<ArtistInput> {
    /** 头部的大图，不写就用头像 */
    backdropUrl?: string | null
    description?: string
    /** 头部的几句话，例如 '120 万粉丝' */
    facts?: string[]
    /** 账号里有没有关注他。应用里的关注按钮看的是应用自己的收藏 */
    followed?: boolean
    /** 下面有哪些标签，内容由 artistItems 给出。不写就是歌曲和专辑 */
    tabs?: ListKind[]
  }

  type ExploreSection = {
    /** 要有 more，或者放在首页上，就得有编号，而且不能变 */
    id?: string
    /** 可以分语言写，例如 'title:en' */
    title: string
    [localized: `title:${string}`]: string
    /** 标题能点开完整的一页，内容由 exploreMore 给出 */
    more?: boolean
  } & (
    | { type?: 'playlists'; items: PlaylistInput[] }
    | { type: 'songs'; items: SongInput[] }
    | { type: 'albums'; items: AlbumInput[] }
    | { type: 'artists'; items: ArtistInput[] }
  )
  type SectionPage = ExploreSection[] | { items: ExploreSection[]; hasMore?: boolean }

  interface Stream {
    url: string
    /** 备用地址，第一个打不开时依次尝试 */
    urls?: string[]
    /** 播放器请求这个地址时附加的请求头 */
    headers?: Record<string, string>
    mimeType?: string
    /** 实际给出的音质，省略时视为用户要的音质。自己起名的那几档写它的 id */
    quality?: Quality | (string & {})
    durationMs?: number
    /** 只有一段试听时写 true，或者写出是歌里的哪一段。不会当成整首歌缓存和下载 */
    preview?: boolean | { startMs?: number; endMs?: number }
    /** 放起来时提示的一句话，可以带一个按钮 */
    notice?: string | { text: string; action?: SongAction }
    /** 这首歌有哪几档音质，省略表示都有 */
    available?: (Quality | (string & {}))[]
    /** 地址还能用多久，毫秒。到时间应用会先来要新的 */
    expiresInMs?: number
    /** 文件大小（字节）和 MD5，下载好以后会核对，写错了就下载不成 */
    size?: number
    md5?: string
    /** 文件的编号。地址换了、编号没变，下到一半的就能接着下 */
    fileId?: string
    /** 这几项只用来显示 */
    codec?: string
    bitrateKbps?: number
    sampleRateHz?: number
    bitDepth?: number
  }

  /** 应用为什么来要播放地址 */
  interface UrlRequest {
    /** 马上放、提前取下一首、换一个新地址、下载、投屏 */
    reason: 'play' | 'next' | 'refresh' | 'download' | 'cast'
    network: 'wifi' | 'cellular' | 'offline' | null
    /** 刚才放不出来的那个地址，status 是服务器的回答。请换一个 */
    rejected: { url: string; status: number | null } | null
  }

  /** 提示旁边的按钮：打开自己的一个页面、一个网页，或者自己的登录窗口。title 省略时应用按要做的事取名 */
  type SongAction =
    | { title?: string; page: string; params?: Record<string, unknown> }
    | { title?: string; url: string }
    | { title?: string; login: true }

  interface Refusal {
    /** 可以是自己的一个英文词。应用只认得 login，会带用户去登录 */
    reason?: 'login' | 'member' | 'purchase' | 'region' | 'unavailable' | 'limit' | (string & {})
    /** 照原样给用户看 */
    message?: string
    action?: SongAction
    /** 接着要低一档的音质，都不行才提示 */
    tryLower?: boolean
  }

  /** 自己起名的一档音质。like 是四个通用档位里最接近的一个，省略时和前一档一样 */
  interface QualityLevel {
    id: string
    title: string
    detail?: string
    like?: Quality
    [translated: `title:${string}` | `detail:${string}`]: string | undefined
  }

  /** 放的只是一段试听，或者放不了的时候才有内容，平时都是 null */
  interface Limit {
    preview: { startMs: number | null; endMs: number | null } | null
    /** 来源说的原因 */
    reason: string | null
    /** 来源给用户看的话 */
    message: string | null
  }

  interface Lyrics {
    /** LRC 文本 */
    lyric: string
    translated?: string
    romanized?: string
  }

  interface LoginField {
    key: string
    title: string
    /** server：自建服务器地址，填写后该主机加入联网名单 */
    type?: 'text' | 'password' | 'server'
    placeholder?: string
  }

  /** 账号卡片上除了名字以外的内容，写成 null 就是去掉 */
  interface AccountCard {
    /** 主机必须在联网名单里 */
    avatarUrl?: string | null
    /** 名字下面的一行字，最多 80 个字符 */
    detail?: string | null
    /** 名字旁边的标记，最多 16 个字符 */
    badge?: string | null
    /** badge 到什么时候为止，过了就不再显示。毫秒，或者 '2027-01-31' 这样的日期 */
    expiresAt?: number | string | null
  }

  /** name 不能是空的，也不能只有空格。session 加密保存，用 neri.account.session() 取回，转成文本后最长 65536 个字符 */
  interface LoginResult {
    name: string
    session?: Json
    /** 后面四项写在账号卡片上，见 AccountCard */
    avatarUrl?: string | null
    detail?: string | null
    badge?: string | null
    expiresAt?: number | string | null
  }

  interface QrCode {
    /** 画成二维码的内容，通常是一个网址 */
    text: string
    /** 原样交给 check */
    ticket?: Json
    hint?: string
  }

  interface QrLogin {
    create(): Promise<string | QrCode> | string | QrCode
    /** 每 2 秒问一次，登录好了就返回账号 */
    check(ticket: any): Answer<'waiting' | 'scanned' | 'expired' | LoginResult>
  }

  /** 只有登录页和联网名单里写明的主机的 cookie */
  interface WebPage {
    cookies: Record<string, string>
    url: string
    userAgent: string
  }

  interface WebLogin {
    /** 主机要在联网名单里 */
    url: string
    /** 出现这些 cookie 就算登录好了，不写就由用户点“完成” */
    done?: string | string[]
    finish(page: WebPage): Promise<LoginResult> | LoginResult
  }

  /** submit、qr 和 web 至少写一个 */
  interface Login {
    hint?: string
    fields?: LoginField[]
    /** 每个字段都在 values 里，用户没填的是 '' */
    submit?(values: Record<string, string>): Promise<LoginResult> | LoginResult
    qr?: QrLogin
    web?: WebLogin
    /** 用旧的 session 换新的，换不了返回 null，或者 throw neri.account.expired('原因') */
    refresh?(session: any): Answer<{ session: Json; name?: string } & AccountCard>
    /** 登录多少小时以后该续期，不写就只在失效时续 */
    refreshHours?: number
    logout?(): unknown
  }

  /** 登录的账号。at 是登录或上次续期的时刻；expired 表示续不上了，正等着用户重新登录 */
  interface Account {
    name: string
    at: number
    expired: boolean
    avatarUrl: string | null
    detail: string | null
    badge: string | null
    /** 毫秒 */
    expiresAt: number | null
  }

  interface Source {
    /** 显示在探索页、媒体库和登录页上的名字，可以分语言写，例如 'name:en' */
    name: string
    [localized: `name:${string}`]: string
    /** 支持的音质，低的在前。省略表示应用要什么就直接传给 url() */
    qualities?: (Quality | QualityLevel)[]
    login?: Login
    /** 标签名字前面和歌曲来源上的图标，写法和 neri.ui.icon 一样 */
    icon?: Icon
    /** 能搜哪几类。不写就只搜歌 */
    searchKinds?: ListKind[]
    /** kind 是 searchKinds 里的编号，返回对应的内容 */
    search?(query: string, page: number, kind: string): Promise<ListPage> | ListPage
    /** 搜索框下面的词。text 为空时是热搜 */
    suggest?(text: string): Promise<string[]> | string[]
    /** 放不了时抛出 neri.source.refused */
    url?(song: Song, quality: Quality | (string & {}), request: UrlRequest): Promise<string | Stream> | string | Stream
    lyric?(song: Song): Promise<string | Lyrics | null | undefined> | string | Lyrics | null | undefined
    playlists?(): Promise<PlaylistInput[]> | PlaylistInput[]
    playlist?(id: string, page: number): Promise<PlaylistPage> | PlaylistPage
    album?(id: string, page: number): Promise<AlbumPage> | AlbumPage
    artist?(id: string): Promise<ArtistPage> | ArtistPage
    /** tab 是 tabs 里的编号 */
    artistItems?(id: string, tab: string, page: number): Promise<ListPage> | ListPage
    /** 返回新歌单的 id */
    create?(title: string): Promise<string | { id: string }> | string | { id: string }
    /** songs 都是这个音源的歌 */
    add?(id: string, songs: Song[]): unknown
    remove?(id: string, songs: Song[]): unknown
    /** 只给用户自己的歌单，也就是没有写 editable: false 的 */
    rename?(id: string, change: { title: string; description: string }): unknown
    /** 应用已经问过用户 */
    delete?(id: string): unknown
    /** 用户收藏或取消收藏了一首你的歌。用户在账号卡片上打开“同步喜欢的歌曲”以后才会调用 */
    like?(song: Song, liked: boolean): unknown
    /** 按顺序回答每一首在平台上喜欢没有，说不准的写 null。一次最多 100 首 */
    liked?(songs: Song[]): Answer<(boolean | null)[]>
    /** 用户在应用里收藏了歌单或专辑、关注了歌手，或者取消了 */
    save?(target: SourceTarget, saved: boolean): unknown
    savedAlbums?(page: number): Promise<SavedPage<AlbumInput>> | SavedPage<AlbumInput>
    savedArtists?(page: number): Promise<SavedPage<ArtistInput>> | SavedPage<ArtistInput>
    /** parent 不是 null 时要的是那一条下面的回复 */
    comments?(target: SourceTarget, query: { page: number; sort: 'hot' | 'new'; parent: string | null }): Promise<CommentPage> | CommentPage
    /** replyTo 是回复的那一条的 id，不是回复时是 null */
    comment?(target: SourceTarget, text: string, replyTo: string | null): unknown
    likeComment?(target: SourceTarget, id: string, liked: boolean): unknown
    /** 分享时用的网址，没有就返回 null */
    link?(target: SourceTarget): Answer<string>
    /** 哪些网站的链接归你管，写主机名。不能写 *，也不能写内置平台的网站 */
    linkHosts?: string | string[]
    /** 用户贴进来的链接，只有 linkHosts 里的网站的。不认识就返回 null */
    open?(url: string): Answer<OpenedLink>
    /** 和这首相似的歌，最多 100 首 */
    similar?(song: Song): Promise<SongInput[]> | SongInput[]
    /** 一直放下去的电台，快放完时会再来要。从媒体库开始时 song 是 null。recent 是这一轮放过的，最多 20 首 */
    radio?(query: { song: Song | null; recent: Song[] }): Promise<SongInput[]> | SongInput[]
    /** 用户听完或切走了一首你的歌。用户在账号卡片上打开“上报播放记录”以后才会调用 */
    played?(record: { song: Song; playedMs: number; completed: boolean }): unknown
    /** 探索页的分类 */
    tags?: (string | { id: string; title: string; [localized: string]: unknown })[]
    /** tag 是选中的分类，没选时是 null */
    explore?(query: { tag: string | null; page: number }): Promise<SectionPage> | SectionPage
    /** 一个分区完整的内容，首页的分区也用它 */
    exploreMore?(section: string, page: number): Promise<ListPage> | ListPage
    /** 放在首页的分区，用户可以移动和隐藏每一个 */
    home?(): Promise<ExploreSection[]> | ExploreSection[]
  }

  /** off 不循环，all 列表循环，one 单曲循环 */
  type RepeatMode = 'off' | 'all' | 'one'

  interface PlayerState {
    song: Song | null
    playing: boolean
    positionMs: number
    durationMs: number
    repeat: RepeatMode
    shuffle: boolean
    /** 1 是原速 */
    speed: number
    /** 放的只是一段试听时才有内容，这三项和 Limit 一样 */
    preview: Limit['preview']
    reason: string | null
    message: string | null
  }

  interface Queue {
    items: Song[]
    /** 正在播放的序号，空队列是 -1 */
    index: number
  }

  /** 正在播放的歌的歌词，都是 LRC 文本，没有的是 null */
  interface CurrentLyrics {
    lyric: string | null
    translated: string | null
    romanized: string | null
  }

  /**
   * 交还给应用的歌：应用给过的歌原样传回来、自己音源的歌，或者 { source: 'netease', id, title } 这样只有平台编号的歌。
   * 单独一首、数组和 player.queue() 的结果都可以
   */
  type Songs = Song | SongInput | (Song | SongInput)[] | Queue

  /** 内置平台。bilibili 的歌单是收藏夹，没有“喜欢” */
  type PlatformId = 'netease' | 'bilibili' | 'youtube'

  interface Platform {
    id: PlatformId
    name: string
    signedIn: boolean
  }

  /** liked 是不是平台自己的“我喜欢的音乐” */
  interface PlatformPlaylist {
    id: string
    title: string
    songCount: number
    liked: boolean
    coverUrl: string | null
  }

  /** score 满分 100，sure 表示可以直接采用 */
  interface Match {
    song: Song
    score: number
    sure: boolean
    /** 只有没查成的那一首才有，见 FailedMatch */
    error?: undefined
  }

  /** 一组歌里没查成的那一首，例如平台暂时没有响应。error 是原因 */
  interface FailedMatch {
    song: null
    score: 0
    sure: false
    error: string
  }

  /** 应用开着时每隔几小时做一次。hours 从 0.5 到 720，超出时按最接近的算。最多 10 件，同一个模组的一件做完再做下一件 */
  interface Task {
    id: string
    hours: number
    run(): unknown
  }

  /** 应用已经核对过来源和密钥，请求内容最多 2 MB */
  interface ServerRequest {
    method: 'GET' | 'HEAD' | 'POST' | 'PUT' | 'PATCH' | 'DELETE' | 'OPTIONS'
    path: string
    /** 路径里 :名字 对应的内容 */
    params: Record<string, string>
    query: Record<string, string>
    /** 名字一律小写。密钥不在里面 */
    headers: Record<string, string>
    /** 对方的 IP 地址 */
    remote: string
    text(): string
    /** 内容不是 JSON 时对方会得到 400 */
    json(): any
    form(): Record<string, string>
    bytes(): Uint8Array
  }

  /** json、html、text、file、bytes 和 stream 只写一个。内容最多 5 MB，file 不受这个限制 */
  interface ServerContent {
    /** 默认 200 */
    status?: number
    headers?: Record<string, string | number>
    json?: unknown
    html?: string
    /** 包里的文件，例如 'www/index.html'。应用直接读，没有时回答 404 */
    file?: string
    text?: string
    bytes?: Uint8Array | ArrayBuffer
    /** 内容类型，例如 image/png */
    type?: string
    /** 不马上结束，接着收 neri.server.push 发到这个频道的内容。浏览器里用 EventSource 接 */
    stream?: string
    /** 和 stream 一起用，接上以后先发的第一条 */
    data?: unknown
  }

  /** 字符串按纯文本回答，什么都不返回是 204 */
  type ServerAnswer = ServerContent | string | null | undefined | void

  interface Server {
    /** 1024 到 65535，不能是应用自己在用的 */
    port: number
    /** 键是方法加路径，例如 'GET /songs/:id'。HEAD 也交给 GET 的函数 */
    routes?: Record<string, (request: ServerRequest) => ServerAnswer | Promise<ServerAnswer>>
    /** routes 里没有写到的请求 */
    onRequest?(request: ServerRequest): ServerAnswer | Promise<ServerAnswer>
    /** 让同一网络里的设备也能访问，还需要 server.lan 权限。没有这项权限时只在本机开放 */
    lan?: boolean
    /** 不需要密钥，谁都能访问 */
    open?: boolean
    /** 允许访问的网站，例如 'https://example.com'。不支持 '*' */
    origins?: string | string[]
  }

  /** 地址里已经带上密钥，不要发给别人 */
  interface ServerAddress {
    port: number
    open: boolean
    /** 在这台手机上打开的地址，没有开成时是 null */
    local: string | null
    /** 同一网络里的设备用的地址，没有开给它们或者没有连上网络时是 null */
    lan: string | null
    problem: 'invalid' | 'reserved' | 'in-use' | 'failed' | null
  }

  /** 每种环节都能写的内容 */
  interface AudioNodeBase {
    /** 之后用 neri.audio.set 改它时的名字，不写时是种类加序号，例如 reverb3 */
    id?: string
    /** 0 是原来的声音，1 是全部处理过的。reverb 默认 0.25，delay 0.3，chorus 0.5，其余是 1 */
    mix?: number
    /** false 时声音原样通过 */
    enabled?: boolean
  }

  /** 每种环节的参数。频率是 Hz，增益是 dB，时间是毫秒（混响的 decay 是秒）。超出范围的会被收回来 */
  interface AudioNodeParams {
    /** -60 到 12，-60 是静音 */
    gain: { gain?: number }
    /** frequency 10 到 22000，q 0.1 到 18，gain -24 到 18 */
    peak: { frequency?: number; q?: number; gain?: number }
    lowshelf: { frequency?: number; q?: number; gain?: number }
    highshelf: { frequency?: number; q?: number; gain?: number }
    lowpass: { frequency?: number; q?: number }
    highpass: { frequency?: number; q?: number }
    bandpass: { frequency?: number; q?: number }
    notch: { frequency?: number; q?: number }
    /** time 1 到 1000，feedback 0 到 0.9，tone 是回声里保留的最高频率 */
    delay: { time?: number; feedback?: number; tone?: number; pingpong?: boolean }
    /** rate 0.02 到 10，depth 0 到 10，delay 0.5 到 30，feedback 0 到 0.9 */
    chorus: { rate?: number; depth?: number; delay?: number; feedback?: number }
    /** decay 0.1 到 10 秒，size、damping、width 0 到 1，predelay 0 到 200 */
    reverb: { decay?: number; size?: number; damping?: number; predelay?: number; width?: number }
    /** threshold -60 到 0，ratio 1 到 20，attack 0.1 到 200，release 5 到 2000，knee 0 到 24，makeup 0 到 12 */
    compressor: { threshold?: number; ratio?: number; attack?: number; release?: number; knee?: number; makeup?: number }
    /** ceiling -24 到 0，release 5 到 1000 */
    limiter: { ceiling?: number; release?: number }
    /** 0 到 24 */
    saturation: { drive?: number }
    /** rate 0.05 到 20，depth 和 spread 0 到 1 */
    tremolo: { rate?: number; depth?: number; spread?: number }
    /** width 0 到 2，1 不变。monoBelow 0 到 300，低于它的声音变成单声道 */
    width: { width?: number; monoBelow?: number }
    /** -1 是左，1 是右。balance 只调小另一边，pan 会把另一边的声音移过来 */
    balance: { position?: number }
    pan: { position?: number }
    /** 左输出 = ll×左 + lr×右，右输出 = rl×左 + rr×右，-1 到 1。mode 是现成的混法 */
    channels: { mode?: 'mono' | 'swap' | 'left' | 'right' | 'side'; ll?: number; lr?: number; rl?: number; rr?: number }
    /** 0 到 1 */
    crossfeed: { amount?: number }
  }

  type AudioNodeType = keyof AudioNodeParams

  type AudioNode = { [K in AudioNodeType]: { type: K } & AudioNodeBase & AudioNodeParams[K] }[AudioNodeType]

  /** 效果链现在怎么样 */
  interface AudioState {
    active: boolean
    /** 没有起作用的原因，起作用时是 null */
    reason: null | 'none' | 'permission' | 'full' | 'idle' | 'starting' | 'offload' | 'usb' | 'cast' | 'format' | 'overload' | 'unavailable'
    /** 占用一个处理器核心的百分之几 */
    cpu: number
    /** 最后的保护压低了多少 dB */
    reduction: number
    /** 每个环节实际使用的参数 */
    nodes: { id: string; type: AudioNodeType; enabled: boolean; mix: number; [param: string]: Json }[]
    /** 超出范围被改掉的参数 */
    notes?: string[]
  }

  /** 用户的本地歌单 */
  interface LibraryPlaylist {
    id: string
    title: string
    songCount: number
    /** 是不是“我喜欢的音乐” */
    favorites: boolean
  }

  type CollectionKind = 'playlist' | 'album' | 'artist'

  /** 别人的歌单、一张专辑或一位歌手。platform、kind 和 id 合起来才指得明白是哪一个 */
  interface Collection {
    platform: PlatformId
    kind: CollectionKind
    id: string
    title: string
    /** 谁建的，或者专辑的歌手，不知道时为空 */
    creator: string
    songCount: number | null
    coverUrl: string | null
    /** 不是用户自己建的，不能往里面加歌 */
    editable: false
    /** 收藏的时刻，只有 neri.library.saved 才有 */
    savedAt?: number
  }
  type CollectionKey = Pick<Collection, 'platform' | 'kind' | 'id'>
  type CollectionInput = CollectionKey & Pick<Collection, 'title'> & Partial<Collection>

  /** 一次一页。next 传给下一次的 after，没有下一页时是 null */
  interface Listing<T> {
    items: T[]
    next: number | null
  }
  interface PageQuery {
    after?: number
    /** 1 到 500，默认 100 */
    limit?: number
  }

  /** 头尾两天都算在内。写了 days 就不看 from 和 to，都不写是全部 */
  interface HistoryRange {
    days?: number
    /** 例如 '2026-01-31' */
    from?: string
    to?: string
  }
  interface HistoryQuery extends HistoryRange, PageQuery {
    /** 默认 plays。records 和 days 总是最近的在前 */
    sort?: 'plays' | 'time' | 'recent' | 'first'
  }
  interface Plays {
    plays: number
    listenMs: number
    /** 时刻，单位毫秒 */
    firstAt: number | null
    lastAt: number | null
  }
  interface PlayedSong extends Plays {
    song: Song
  }
  interface PlayedRecord extends PlayedSong {
    day: string
  }
  interface PlayedGroup {
    name: string
    songs: number
    plays: number
    listenMs: number
    coverUrl: string | null
  }
  interface PlayedDay {
    day: string
    songs: number
    plays: number
    listenMs: number
  }
  interface HistorySummary {
    songs: number
    artists: number
    albums: number
    plays: number
    listenMs: number
    activeDays: number
    firstAt: number | null
    /** 周一到周日各听了多久 */
    weekdays: number[]
    /** 0 点到 23 点各听了多久 */
    hours: number[]
    /** 有一部分老记录不知道是哪一天的，按天算会少一些 */
    undated: boolean
  }

  interface Download {
    song: Song
    sizeBytes: number
    /** 小写的扩展名，例如 flac，不知道时为空 */
    format: string
    downloadedAt: number
  }
  /** songs 和 sizeBytes 是全部符合条件的，不只这一页 */
  interface DownloadPage extends Listing<Download> {
    songs: number
    sizeBytes: number
  }

  /** 一首歌听完，或者没听完就换了歌 */
  interface Finished {
    song: Song
    /** 真正听了多久，暂停和拖动不算 */
    playedMs: number
    completed: boolean
  }

  /** 应用自带的图标，编辑器的图标库里看得到样子 */
  type IconName =
    | 'MusicNote' | 'Album' | 'Headphones' | 'GraphicEq' | 'Mic' | 'Radio' | 'Speaker' | 'Piano' | 'Nightlife'
    | 'LibraryMusic' | 'QueueMusic' | 'Lyrics' | 'PlayCircle' | 'Equalizer' | 'Podcasts' | 'Home' | 'Cottage' | 'Explore'
    | 'Search' | 'Public' | 'Settings' | 'Tune' | 'Extension' | 'Code' | 'Terminal' | 'Storage' | 'Cloud' | 'Download'
    | 'Link' | 'Translate' | 'Subtitles' | 'FilterAlt' | 'SwapHoriz' | 'History' | 'Timer' | 'Person' | 'Folder'
    | 'Bookmark' | 'Build' | 'Info' | 'Warning' | 'CheckCircle' | 'Add' | 'Delete' | 'Edit' | 'Share' | 'Sync' | 'Palette'
    | 'Brush' | 'Wallpaper' | 'Image' | 'Favorite' | 'Star' | 'WbSunny' | 'DarkMode' | 'AcUnit' | 'WaterDrop' | 'Air' | 'Bolt'
    | 'LocalFireDepartment' | 'Eco' | 'LocalFlorist' | 'Park' | 'Landscape' | 'Waves' | 'Celebration' | 'Cake'
    | 'CardGiftcard' | 'EmojiEvents' | 'SportsEsports' | 'Casino' | 'Coffee' | 'Icecream' | 'Pets' | 'RocketLaunch'
    | 'Flight' | 'Sailing' | 'Anchor' | 'Diamond' | 'Lightbulb' | 'Mood'

  /** 弹窗里的图标：自带图标的名字，或者和 neri.ui.icon 一样自己画。写错的名字会报错 */
  type DialogIcon = IconName | (string & {}) | Exclude<Icon, string>

  interface DialogItem {
    title: string
    detail?: string
    /** 选中时得到的内容，省略时是 title */
    value?: Json
    icon?: DialogIcon
    /** 写 heading 就是分组的小标题，点不了 */
    type?: 'heading'
  }

  /** 从列表里挑几项。省略 multiple 时只能选一项，得到它的 value；multiple 为 true 时得到数组 */
  interface ChoiceField {
    key: string
    type: 'choice'
    title: string
    description?: string
    options: (string | number | DialogItem)[]
    multiple?: boolean
    /** 至少选几项才能确认，单选默认 1，多选默认 0 */
    min?: number
    /** 多选时最多选几项 */
    max?: number
    /** 一打开就选中的 value，多选时是数组。找不到的当作没选 */
    default?: Json
  }

  interface DialogButton {
    title: string
    /** 点了以后得到的内容，省略时是 title */
    value?: Json
    /** danger 用警示色，留给找不回来的操作 */
    tone?: 'normal' | 'danger'
  }

  interface DialogImage {
    /** 主机要写在 @permission network 后面，平台歌曲自己的封面除外 */
    url: string
    /** wide 是 16:9 的横幅，square 是方形，默认 wide */
    shape?: 'wide' | 'square'
    /** 图上是什么，读屏时念出来 */
    description?: string
  }

  /**
   * 只写 title 是确认框，得到 true；写了 items 是列表，得到选中的 value；写了 fields 是表单，得到 { key: 内容 }；
   * 写了 buttons 得到所点按钮的 value，同时有表单时是 { button, values }。
   * 模组的名字和关闭按钮由应用加上，去不掉
   */
  interface Dialog {
    title: string
    message?: string
    /** dialog 在屏幕中间，sheet 从底部升起，默认 dialog */
    style?: 'dialog' | 'sheet'
    /** mod 是模组自己的图标。有图片时不画图标 */
    icon?: 'mod' | DialogIcon
    image?: string | DialogImage
    /** 加上 choice 的选项一共最多 500 项，很长时会有搜索框 */
    items?: (string | number | DialogItem)[]
    /** 写法和 @setting 一样，不能用 button，最多 20 项 */
    fields?: (Setting | ChoiceField | { type: 'heading'; title: string })[]
    /**
     * 页面的内容块，写法和 load 返回的一样，还要有权限 ui.page。写了 id 的控件和 fields 一样合成回答，
     * page.back(回答) 由脚本自己关掉。一个模组同时只能开一个这样的弹窗
     */
    blocks?: PageBlocks | ((page: Page) => PageContent | Promise<PageContent>)
    /** 换掉确认按钮，最多两个，第一个是主按钮 */
    buttons?: (string | DialogButton)[]
    confirm?: string
    cancel?: string
  }

  /** 屏幕底部的提示条，所有模组一共只显示一条，按先后排队 */
  interface Snackbar {
    /** 最多 200 个字，前面会带上模组的名字 */
    text: string
    icon?: 'mod' | DialogIcon
    /** 图标的颜色，没写图标时自带一个 */
    tone?: 'normal' | 'success' | 'warning' | 'error'
    action?: SnackbarAction
    /** short 是 4 秒，long 是 8 秒，也可以写 1500 到 15000 毫秒 */
    duration?: 'short' | 'long' | number
  }

  /** 点了以后运行 onClick，或者打开自己的一页，或者打开网页（要有 ui.share，先给用户看网址） */
  type SnackbarAction = { /** 最多 20 个字 */ title: string } & (
    | { onClick(): unknown }
    | { page: string; params?: Record<string, Json>; onClick?(): unknown }
    | { url: string; onClick?(): unknown }
  )

  interface Progress {
    title: string
    /** 进度条上面的一行字，最多 200 个字 */
    message?: string
    /** 0 到 1，省略或 null 是不知道还要多久 */
    value?: number | null
    icon?: 'mod' | DialogIcon
    cancel?: string
    onCancel?: () => void
  }

  interface ProgressHandle {
    /**
     * 改进度和文字。value 写 null 是不知道还要多久，写 undefined 是不变。
     * 用户点了取消或者弹窗已经关掉时返回 false，看到就该停下
     */
    update(value?: number | null, message?: string): boolean
    close(): void
    /** 用户点了取消 */
    readonly cancelled: boolean
  }

  interface MenuItem {
    /** 同一个模组里不重复 */
    id: string
    title: string
    icon?: Icon
    /** 只出现在这些来源的歌、歌单、专辑和歌手上，省略时都有 */
    sources?: Song['source'] | Song['source'][]
    /** 省略时只在歌曲的菜单里 */
    targets?: 'song'
    onClick(song: Song): unknown
  }

  /** 出现在歌单、专辑、歌手的菜单里，或者多选歌曲时。onClick 的第二个参数是点的哪一种 */
  interface TargetedMenuItem<T extends keyof Targets = keyof Targets> extends Omit<MenuItem, 'targets' | 'onClick'> {
    targets: T | readonly T[]
    onClick(about: Targets[T], target: T): unknown
  }

  interface Targets {
    song: Song
    /** 选中的歌，最多 1000 首 */
    songs: Song[]
    playlist: Subject
    album: Subject
    artist: Subject
  }

  /** 用户正在看的歌单、专辑或歌手，可以直接交给 neri.library.save */
  interface Subject {
    kind: 'playlist' | 'album' | 'artist'
    /** 平台，local 是手机里的，server 是自建服务器，也可以是音源模组的 id */
    platform: Song['source']
    /** 手机里的专辑和歌手、自建服务器里的内容没有公开的编号，这时只能用来认出是不是同一个 */
    id: string
    title: string
    coverUrl?: string
    creator?: string
    songCount?: number
  }

  type SwipeKind =
    | 'swipeLeft' | 'swipeRight' | 'twoFingerTap'
    | 'twoFingerSwipeLeft' | 'twoFingerSwipeRight' | 'twoFingerSwipeUp' | 'twoFingerSwipeDown'

  /**
   * 播放页上的一个手势，写在最外层。同一处的同一种手势每个模组只能登记一次
   *
   * 封面还有 tap 和 drag：drag 左右拖动封面，动画由应用画，松手才告诉你方向，总是由你接手
   */
  type Gesture =
    | GestureOf<'cover', 'tap' | 'doubleTap' | 'longPress' | SwipeKind>
    | GestureOf<'lyrics' | 'player', 'doubleTap' | 'longPress' | SwipeKind>
    | { area: 'cover'; kind: 'drag'; replace?: true; onGesture(gesture: { area: 'cover'; kind: 'drag'; direction: 'next' | 'previous' }): unknown }

  interface GestureOf<A extends 'cover' | 'lyrics' | 'player', K extends string> {
    /** player 是播放页上封面、歌词和按钮以外的地方 */
    area: A
    kind: K
    /** true 表示由你接手，应用自己的同一个手势不再生效。不写就是只听 */
    replace?: boolean
    onGesture(gesture: { area: A; kind: K }): unknown
  }

  /** 放不了的原因：没有登录或登录过期、没有播放地址、有地址却放不出来 */
  type PlaybackFailure = 'login' | 'unavailable' | 'playback'

  /** 声音从哪里出来，不说设备的名字 */
  type Output = 'speaker' | 'wired' | 'bluetooth' | 'usb' | 'other'

  interface Events {
    /** 换歌 */
    'player.track': PlayerState
    /** 播放或暂停 */
    'player.state': PlayerState
    /** 一首歌听完或被切走 */
    'player.finished': Finished
    /** 一首歌自己放到了结尾，手动切歌不算 */
    'player.completed': { song: Song; durationMs: number }
    /** 播放队列有改动，内容用 player.queue() 读 */
    'queue.changed': { size: number; index: number }
    /** 唱到了新的一行 */
    'lyrics.line': LyricLine
    /** 唱到了新的一个字，歌词要有逐字时间 */
    'lyrics.word': LyricWord
    /** 节拍、情绪和高潮位置算好了，有新的结论会再送一次 */
    'audio.analysis': Analysis
    /** 本地歌单有改动 */
    'library.changed': Record<string, never>
    /** 收藏或取消收藏了一首歌，模组自己改的也算。一次变了超过 20 首时不逐首通知 */
    'library.favorite': { song: Song; favorite: boolean }
    /** 一首歌下载好了 */
    'download.finished': { song: Song }
    /** 用户改了模组设置，参数是全部设置 */
    'settings.changed': Record<string, boolean | number | string>
    /** 模组音源自己说了原因时，reason 是它写的那个词 */
    'player.error': { song: Song; reason: PlaybackFailure | (string & {}); message: string | null; preview: null }
    'player.seeked': { song: Song; positionMs: number }
    /** 从这一个往下都会先送来现在的样子，之后有变化才送 */
    'player.mode': { repeat: 'off' | 'all' | 'one'; shuffle: boolean; speed: number }
    /** quality 只有按档位给音频的平台才有，其他几项不知道时是 null */
    'player.quality': Limit & {
      song: Song
      quality: Quality | null
      /** 模组音源自己的那一档的 id */
      level: string | null
      codec: string | null
      bitrateKbps: number | null
      sampleRateHz: number | null
      bitDepth: number | null
    }
    'output.changed': { output: Output }
    /** 媒体音量，0 到 100 */
    'volume.changed': { volume: number }
    /** 定时停止。没有定时的时候 mode 是 null，totalMs 只有倒计时才有 */
    'timer.changed': { mode: 'countdown' | 'countdownThenSong' | 'song' | 'queue' | null; totalMs: number }
    'network.changed': { network: 'wifi' | 'cellular' | 'offline'; metered: boolean }
    'power.changed': { charging: boolean; saver: boolean }
    /** 应用的界面显示出来或收起来 */
    'app.visible': { visible: boolean }
    'app.theme': { dark: boolean }
  }

  /** 时刻都是歌曲里的位置，毫秒。没有在唱时 index 是 -1，text 是空的 */
  interface LyricLine {
    song: Song
    index: number
    text: string
    translation: string | null
    startMs: number
    endMs: number
    /** 没有逐字时间时是空数组 */
    words: { text: string; startMs: number; endMs: number }[]
    playing: boolean
    positionMs: number
    speed: number
  }

  interface LyricWord {
    song: Song
    /** 这一行的文字 */
    line: string
    lineIndex: number
    /** 这一行的第几个字，从 0 开始 */
    index: number
    text: string
    startMs: number
    endMs: number
  }

  interface Analysis {
    song: Song
    bpm: number | null
    /** 高潮的位置，毫秒 */
    climaxes: { startMs: number; endMs: number }[]
    /** share 加起来是 1；energy 0 沉静 1 亢奋；brightness 0 低落 1 明快 */
    moods: { name: string; share: number; energy: number; brightness: number }[]
    tags: string[]
  }

  interface SoundOptions {
    /** 40 Hz 到 16 kHz 分成几段，1 到 128，默认 32 */
    bands?: number
    /** 每秒最多几次，1 到 30，默认 20 */
    fps?: number
    /** 波形要几个点，0 到 256，默认 0 不要 */
    waveform?: number
    /** 应用退到后台以后还听不听，默认 false */
    background?: boolean
  }

  /** 正在响的这一刻。没有特别说明的都是 0 到 1 */
  interface SoundFrame {
    /** 在歌里的位置 */
    positionMs: number
    /** 从低音到高音每一段有多响，已经平滑 */
    bands: number[]
    /** 250 Hz 以下 */
    low: number
    /** 250 Hz 到 4 kHz */
    mid: number
    /** 4 kHz 以上 */
    high: number
    /** 从上一帧到现在的平均响度和最高点 */
    rms: number
    peak: number
    /** 从上一帧到现在的鼓点有多重，没有是 0 */
    beat: number
    /** -1 到 1，选项里要了才有 */
    waveform?: number[]
  }

  interface SoundState {
    live: boolean
    /** 听不到的原因。idle 是脚本没有在听，unsupported 是声音没有经过应用，failed 是函数一直出错、应用不再送了 */
    reason: null | 'idle' | 'paused' | 'background' | 'casting' | 'unsupported' | 'failed'
  }

  /** 单独一下的触感，和由几下拼成的现成触感 */
  type Feel =
    | 'tick' | 'soft' | 'click' | 'heavy' | 'thud' | 'spin' | 'rise' | 'swell' | 'fall'
    | 'confirm' | 'double' | 'reject' | 'heartbeat' | 'bounce' | 'ripple' | 'charge' | 'knock'

  /** 写 feel，或者写 curve 自己画 */
  type Vibration =
    | {
        feel: Feel
        /** 0 到 1，默认 1 */
        strength?: number
        /** 上一下结束以后停多少毫秒再来，默认 0 */
        after?: number
      }
    | { curve: CurvePoint[] }

  interface CurvePoint {
    /** 变到多强，0 到 1。从静止开始 */
    strength: number
    /** 多清脆，0 低沉，1 尖细，默认 0.5。要较新的手机才分得出来 */
    sharpness?: number
    /** 用多少毫秒变过去，至少 10 */
    ms: number
  }

  interface Haptics {
    /** 现在会不会震。用户在应用里关掉了震动时是 false */
    on: boolean
    /** 分不分得出强弱 */
    strength: boolean
    /** 能不能照着 curve 连续变化。不能时应用用强弱起伏来模仿 */
    curve: boolean
    /** 手机厂家专门调过的触感，其余的由应用模仿 */
    tuned: Feel[]
  }

  /** 改写显示的内容，没有写的不变 */
  interface SongDetails {
    title?: string
    artist?: string
    /** 主机要在联网名单里 */
    coverUrl?: string
  }

  /** 首页的一组。type 是 songs 时 items 是歌，是 playlists 时是歌单、专辑或视频 */
  type Recommendations =
    | { source: string; section: string; type: 'songs'; items: Song[] }
    | { source: string; section: string; type: 'playlists'; items: { id: string; title: string; subtitle: string }[] }

  type Answer<T> = T | null | undefined | Promise<T | null | undefined>

  /** 返回 undefined 或 null 表示不改 */
  interface Hooks {
    'playback.resolve'(input: { song: Song; quality: Quality; reason: 'play' | 'unavailable' }): Answer<string | Stream>
    'lyrics.load'(input: { song: Song; kind: 'original' | 'translation' | 'romanization'; lyric: string }): Answer<string | { lyric: string }>
    'search.results'(input: { source: string; query: string; items: Song[] }): Answer<Song[] | { items: Song[] }>
    /** 真正拿去搜索的文字 */
    'search.query'(input: { source: string; query: string }): Answer<string | { query: string }>
    /** 返回 false 跳过这首歌 */
    'player.beforePlay'(input: { song: Song }): Answer<boolean | { allow: boolean }>
    /** 返回接下来要放的歌。next 是本来的下一首 */
    'player.beforeNext'(input: { song: Song; next: Song | null }): Answer<Song | SongInput | { song: Song | SongInput }>
    /** 用户点了一个歌单以后，返回重新安排的整个队列，只放一首也要写成数组 */
    'queue.transform'(input: { songs: Song[]; index: number }): Answer<(Song | SongInput)[] | { songs: (Song | SongInput)[] }>
    /** 只能从 items 里挑选和排序 */
    'playlist.load'(input: { source: string; id: string; title: string; items: Song[] }): Answer<Song[] | { items: Song[] }>
    /** 只能从 items 里挑选和排序，返回空数组就隐藏这一组 */
    'recommend.results'(input: Recommendations): Answer<Recommendations['items'] | { items: Recommendations['items'] }>
    /** 只改播放队列里显示的内容 */
    'metadata.load'(input: { song: Song }): Answer<SongDetails>
    'cover.load'(input: { song: Song }): Answer<string | { coverUrl: string }>
    /** 返回 false 不下载 */
    'download.before'(input: { song: Song }): Answer<boolean | { allow: boolean }>
    /** 队列放到最后一首时，返回接着放的歌，最多 200 首。song 是最后一首，size 是队列里有几首 */
    'queue.ending'(input: { song: Song; size: number }): Answer<Songs | { songs: Songs }>
    /** 一首歌放不了时怎么办。attempt 是同一首歌第几次来问，最多重试 3 次 */
    'player.recover'(input: { song: Song; reason: PlaybackFailure; attempt: number }):
      Answer<'retry' | 'skip' | 'stop' | { action: 'retry' | 'skip' | 'stop' }>
    /** 这首歌用什么音质，只管这一次播放 */
    'playback.quality'(input: { song: Song; quality: Quality; network: 'wifi' | 'cellular' }): Answer<Quality | { quality: Quality }>
    /** 只有一段试听，或者来源不让放时怎么办，内置平台也一样 */
    'playback.limited'(input: Limit & { song: Song; kind: 'preview' | 'refused' }):
      Answer<'play' | 'skip' | 'stop' | { action: 'play' | 'skip' | 'stop' }>
    /** 返回 false 就不记进最近播放 */
    'history.record'(input: { song: Song }): Answer<boolean | { allow: boolean }>
    /** 通知、锁屏和车机上的两行字，直接返回文字就是只改第一行 */
    'notification.text'(input: { song: Song; line: string | null; translation: string | null; output: Output }):
      Answer<string | { title?: string; subtitle?: string }>
    /** 用户分享一首歌时带的文字 */
    'share.text'(input: { song: Song; text: string; url: string | null }): Answer<string | { text: string }>
    /** 写进下载文件里的歌名和歌手 */
    'download.tags'(input: { song: Song }): Answer<{ title?: string; artist?: string }>
  }

  interface RequestOptions {
    method?: string
    headers?: Record<string, string>
    /** 对象会转成 JSON，URLSearchParams 会当成表单，都会补上 Content-Type */
    body?: string | ArrayBuffer | ArrayBufferView | URLSearchParams | { [key: string]: Json | undefined } | Json[]
    /** 毫秒，默认 15000，最多 60000 */
    timeout?: number
    /** 按二进制读取，用 bytes() 取内容 */
    binary?: boolean
    /** manual 不跟随跳转，自己读 headers.location */
    redirect?: 'follow' | 'manual'
  }

  interface Response {
    ok: boolean
    status: number
    /** 名字一律小写，同名的用逗号连接 */
    headers: Record<string, string>
    /** 跳转之后的最终地址 */
    url: string
    text(): string
    json(): any
    bytes(): Uint8Array
  }

  type UniformValue = number | boolean | number[] | string

  interface Background {
    /** AGSL 源码，省略时只调整内置背景。需要 Android 13 */
    shader?: string
    uniforms?: Record<string, UniformValue>
    /** 0 到 3，默认 1 */
    speed?: number
    /** 跟随节奏的强弱，0 到 3，默认 1 */
    reactivity?: number
    /** -0.5 到 0.5，默认 0 */
    saturation?: number
    /** -0.5 到 0.5，默认 0 */
    brightness?: number
    /** #RRGGBB，最多 5 个 */
    colors?: string[]
  }

  interface Effect {
    shader: string
    /**
     * player.overlay 盖在播放页最上层，是默认值；player.backdrop 画在背景之上、封面和按钮之下；
     * player.cover 作用在封面图上。前两个位置加起来最多三层
     */
    slot?: 'player.overlay' | 'player.backdrop' | 'player.cover'
    uniforms?: Record<string, UniformValue>
    /** 0 到 1，对 player.cover 无效 */
    alpha?: number
  }

  /**
   * slide 并排平移，cards 像拨卡片，stack 拿开上面一张，cube 立方体，flip 翻到背面，
   * flow 前后两首侧着立在旁边，zoom 由远到近，fade 原地淡入淡出
   */
  type CoverStyle = 'slide' | 'cards' | 'stack' | 'cube' | 'flip' | 'flow' | 'zoom' | 'fade'

  /** 换歌时封面怎样过渡。每一帧由应用来画，脚本不用运行 */
  interface CoverMotion {
    style?: CoverStyle
    /** 按按钮和自动切歌时也这样过渡。省略时只管手指拖动 */
    always?: boolean
    /** 自己写的过渡，写了就不看 style。键是封面离中间几张远，-2 到 2，不能是 0；只写一边时另一边是镜像。最多 16 个 */
    poses?: Record<string | number, CoverPose>
    /** 叠在一起时谁在上面。默认是离中间近的 near */
    top?: 'near' | 'previous' | 'next'
    /** 弹簧的力度，40 到 2000，默认 380 */
    stiffness?: number
    /** 0.3 到 2，小于 1 会弹一下，默认 0.88 */
    damping?: number
  }

  /** 封面在某个位置上的样子。省略的字段和停着时一样 */
  interface CoverPose {
    /** 1 是一个封面宽 */
    x?: number
    /** 1 是一个封面高 */
    y?: number
    scale?: number
    /** 在平面里旋转的角度 */
    rotate?: number
    /** 绕横轴翻转的角度 */
    rotateX?: number
    /** 绕竖轴翻转的角度 */
    rotateY?: number
    /** 0 到 1 */
    alpha?: number
    /** 绕哪里转，0 是左边，1 是右边 */
    pivotX?: number
    /** 0 是上边，1 是下边 */
    pivotY?: number
  }

  /** 图标里的一层。先缩放、旋转，再移到 x、y */
  interface IconLayer {
    /** 24×24 画布上的 SVG 路径 */
    path: string
    /** #RRGGBB 或 #AARRGGBB。省略时跟随所在位置的主题色，深浅色都清楚 */
    color?: string
    /** 线宽。省略时填充 */
    stroke?: number
    alpha?: number
    x?: number
    y?: number
    scale?: number
    /** 角度 */
    rotate?: number
    /** 重叠的部分镂空 */
    evenOdd?: boolean
  }

  /** 一条路径、一层、几层，或者选中与未选中各一套。每套最多 64 层 */
  type Icon = string | IconLayer | IconLayer[] | { layers: string | IconLayer | IconLayer[]; selected?: string | IconLayer | IconLayer[] }

  /** 底部导航栏和侧边栏的四个图标，以及首页标题旁边的小装饰（默认没有） */
  type IconSlot = 'nav.home' | 'nav.explore' | 'nav.library' | 'nav.settings' | 'home.title'

  /** 'MM-dd' 每年都算，'yyyy-MM-dd' 只算那一年，两个日期组成的数组是一段时间，首尾都算 */
  type DateRange = string | [from: string, to: string]

  /** 只在指定日期生效的外观，盖在这个模组平时的外观上面 */
  interface ScheduledLook {
    dates: DateRange[]
    background?: Background | null
    effects?: Record<string, Effect>
    texts?: Record<string, Record<string, string>>
    icons?: Partial<Record<IconSlot, Icon>>
    theme?: string | Theme | null
    coverMotion?: CoverStyle | CoverMotion | null
  }

  interface Theme {
    /** #RRGGBB */
    color: string
    /** 用户开了封面取色时，仍然用封面的颜色 */
    followCover?: boolean
  }

  type Data = string | number[] | ArrayBuffer | ArrayBufferView
  type Encoding = 'utf8' | 'hex' | 'base64' | 'latin1'

  /**
   * 权限不足时抛出的错误带有 code，值是 "denied:" 加权限名；请求被取消时是 "aborted"；
   * 移出账号里的歌、取消喜欢、删除歌单、下载或删除下载时用户没有同意，是 "declined"；用户没有登录那个内置平台时是 "signed-out:" 加平台名。
   * 模组自己的登录失效又续不上时是 "account-expired"；create、add、comment 这些会写进账号的函数途中续过期、没有重做时是 "account-renewed"。
   * 菜单和按钮里不处理这些错误的话，应用会用界面的语言告诉用户原因，用户自己没同意的不再提示
   */
  interface ModError extends Error {
    code?: string
  }

  // ---------- 页面 ----------

  /** 一个打开着的页面。load 的第二个参数，内容块里的函数也都拿得到 */
  interface Page<P extends object = Record<string, any>> {
    readonly id: string
    readonly params: P
    /** 随便放点东西，页面关掉就没了 */
    readonly state: Record<string, any>
    readonly closed: boolean
    /** 重新运行 load */
    refresh(): Promise<void>
    /** 换掉整页内容 */
    show(content: PageContent): Promise<void>
    /** 只改一块内容里的几项。那一块要写 id */
    update(id: string, change: Record<string, unknown>): Promise<void>
    open(page: string, params?: Record<string, Json>): Promise<void>
    /** 关掉这一页。在弹窗里可以带上回答，不带时 neri.ui.dialog 得到 null */
    back(answer?: Json): Promise<void>
    /** 页面看得见的时候每隔一段时间运行一次，重新载入时停下。返回的函数用来提前停下 */
    interval(milliseconds: number, run: () => unknown): () => void
    /** 重新载入之前和页面关掉时执行 */
    cleanup(run: () => unknown): void
  }

  interface PageSpec<P extends object = Record<string, any>> {
    /** 同一个模组里不重复 */
    id: string
    title: string
    icon?: Icon
    /** 显示在模组详情里 */
    description?: string
    /** 内容离两边多远，8 到 64，默认 16。24 和应用的首页一样齐 */
    inset?: number
    /** 打开、下拉刷新和重试时运行，最多一分钟 */
    load(params: P, page: Page<P>): PageContent | Promise<PageContent>
    /** 从别的页面回来时再载入一次 */
    refreshOnShow?: boolean
  }

  type PageContent = PageBlocks | { title?: string; blocks: PageBlocks; actions?: PageButton[] } | null | undefined

  /** 可以只写文字，也可以写 条件 && 内容块，或者一层数组套一层 */
  type PageBlocks = (PageBlock | string | null | undefined | false | 0 | PageBlocks)[]

  /** 页面的 id，或者页面和参数，或者自己音源里的一个歌单 */
  type PageTarget = string | { page: string; params?: Record<string, Json> } | { playlist: PlaylistInput } | { album: AlbumInput } | { artist: ArtistInput }

  interface PageAction {
    /** 做完之前显示转圈，也不会重复运行。最多 5 分钟 */
    onClick?(page: Page): unknown
    /** 由应用直接打开，不用等脚本 */
    open?: PageTarget
  }

  interface PageButton extends PageAction {
    title: string
    icon?: Icon
    /** 默认 tonal */
    style?: 'primary' | 'tonal' | 'outline' | 'text' | 'danger'
    enabled?: boolean
  }

  interface PageRow extends PageAction {
    id?: string
    title: string
    detail?: string
    icon?: Icon
    coverUrl?: string | null
    /** 右边的文字 */
    value?: string | number
    danger?: boolean
    enabled?: boolean
    /** 右边三个点里的几项，最多 12 项 */
    menu?: (PageButton | null | undefined | false)[] | null
    /** 右边的小按钮，最多 3 个 */
    buttons?: (PageButton | null | undefined | false)[] | null
    /** 左右滑这一行。只写一个时是往左滑 */
    swipe?: PageButton | { start?: PageButton; end?: PageButton } | null
  }

  interface PageCover extends PageAction {
    id?: string
    title: string
    detail?: string
    coverUrl?: string | null
    /** 没有封面时显示 */
    icon?: Icon
    /** 封面角上的短文字，最多 24 个字 */
    badge?: string | number | null
    /** 封面上的圆按钮，点它不会打开封面 */
    overlay?: PageButton | null
  }

  /** 主题色的名字，后面可以带透明度，例如 'primary/0.4'。也可以是 #RRGGBB 或 #AARRGGBB */
  type PageColor =
    | 'primary' | 'onPrimary' | 'primaryContainer' | 'onPrimaryContainer' | 'secondary' | 'onSecondary' | 'secondaryContainer' | 'onSecondaryContainer'
    | 'tertiary' | 'onTertiary' | 'tertiaryContainer' | 'onTertiaryContainer' | 'error' | 'onError' | 'errorContainer' | 'onErrorContainer'
    | 'background' | 'surface' | 'onSurface' | 'surfaceVariant' | 'onSurfaceVariant' | 'surfaceContainerLow' | 'surfaceContainer' | 'surfaceContainerHigh'
    | 'outline' | 'outlineVariant' | 'transparent' | 'black' | 'white' | (string & {})

  /** 数字，'fill' 占满，'50%' 占一半，不写由内容决定 */
  type PageLength = number | 'fill' | 'wrap' | (string & {})

  /** view、text、image 和 icon 的样子。page.update 只改写了的几项，写 null 恢复成没写过 */
  interface PageStyle {
    /** 一个数，[上下, 左右]，[上, 右, 下, 左]，或者分开写 */
    padding?: number | number[] | { left?: number; top?: number; right?: number; bottom?: number; horizontal?: number; vertical?: number } | null
    gap?: number | null
    align?: 'start' | 'center' | 'end' | 'stretch' | null
    justify?: 'start' | 'center' | 'end' | 'between' | 'around' | 'evenly' | null
    width?: PageLength | null
    height?: PageLength | null
    /** 按比例分剩下的地方 */
    weight?: number | null
    /** 宽除以高 */
    ratio?: number | null
    color?: PageColor | null
    /** 0 度从左到右，90 度从上到下 */
    gradient?: PageColor[] | { colors: PageColor[]; angle?: number } | null
    border?: number | { width: number; color?: PageColor } | null
    /** 一个数，四个数从左上起顺时针，或者 'full' */
    corner?: number | number[] | 'full' | null
    /** 0 到 32 */
    shadow?: number | null
    alpha?: number | null
    rotate?: number | null
    scale?: number | null
    /** [往右, 往下] */
    offset?: [number, number] | null
    /** 虚化，0 到 64。Android 12 以前照原样画 */
    blur?: number | null
  }

  type PageTextLook = 'body' | 'title' | 'caption' | 'code'

  /** 一段文字里的一小段。url 要有权限 ui.share，会先给用户看网址 */
  interface PageSpan extends PageAction {
    text: string
    bold?: boolean
    italic?: boolean
    underline?: boolean
    strike?: boolean
    code?: boolean
    color?: PageColor
    size?: number
    url?: string
  }

  interface PagerPage {
    id?: string
    title: string
    icon?: Icon
    blocks: PageBlocks
  }

  interface PageOption {
    value: string | number | boolean
    title?: string
    /** 只有 chips 会显示 */
    icon?: Icon
  }

  /** 后面还有时取下一页，page 从 2 开始 */
  type PageMore<T> = (number: number, page: Page) => T[] | { items: T[]; hasMore?: boolean } | Promise<T[] | { items: T[]; hasMore?: boolean }>

  type PageChange<T> = (value: T, page: Page) => unknown

  /** 一块内容。id 只在要用 page.update 改它时才需要写。以后会有新的种类，旧版应用跳过不认识的 */
  type PageBlock = { id?: string } & (
    /** sticky 是滚到顶上就停住。写了 onClick 或者 open 时整行都能点，标题后面多一个箭头 */
    | ({ type: 'heading'; text: string; detail?: string; button?: PageButton; sticky?: boolean } & PageAction)
    /** 只写 text，写 markdown，或者用 spans 逐段写。spans 最多 200 段 */
    | {
        type: 'text'; text?: string; markdown?: boolean; spans?: (PageSpan | string)[]; centered?: boolean; selectable?: boolean
        style?: PageTextLook | (PageStyle & { text?: PageTextLook }); size?: number; weight?: number; color?: PageColor; align?: 'start' | 'center' | 'end'; lines?: number
      }
    | { type: 'note'; text?: string; title?: string; tone?: 'info' | 'success' | 'warning' | 'error'; button?: PageButton }
    /** ratio 是宽除以高，默认 16 / 9 */
    | ({ type: 'image'; url: string | null; ratio?: number; caption?: string; style?: PageStyle } & PageAction)
    | ({ type: 'button' } & PageButton)
    | { type: 'buttons'; items: PageButton[] }
    | { type: 'list'; items: PageRow[]; more?: PageMore<PageRow> | null | false }
    /** 点了从那一首开始放这一组。写了 onClick 就改由你处理。paged 是四首一页，和应用首页的榜单一样 */
    | { type: 'songs'; items: (Song | SongInput)[]; numbered?: boolean; rows?: number; paged?: boolean; onClick?(song: Song, page: Page): unknown; more?: PageMore<Song | SongInput> | null | false }
    /** 自己音源里的歌单，点了直接打开 */
    | { type: 'playlists'; items: PlaylistInput[]; grid?: boolean; rows?: number; more?: PageMore<PlaylistInput> | null | false }
    | { type: 'covers'; items: PageCover[]; grid?: boolean; rows?: number; shape?: 'square' | 'round' | 'wide'; more?: PageMore<PageCover> | null | false }
    | { type: 'stats'; items: { title: string; value: string | number; detail?: string; icon?: Icon }[] }
    /** max 是满格的数值，省略时是最大的一条 */
    | { type: 'bars'; items: { title: string; value: number; label?: string }[]; max?: number }
    /** value 从 0 到 1，省略时一直在动 */
    | { type: 'progress'; title?: string; detail?: string; value?: number | null }
    /** 下面几种控件不写 value 时，由应用记着用户改成了什么 */
    | { type: 'tabs'; options: PageOption[]; value?: PageOption['value']; sticky?: boolean; onChange?: PageChange<any> }
    /** multiple 时 value 是数组 */
    | { type: 'chips'; options: PageOption[]; multiple?: boolean; wrap?: boolean; value?: PageOption['value'] | PageOption['value'][] | null; sticky?: boolean; onChange?: PageChange<any> }
    /** 能左右滑动的几页，最多 20 页 */
    | { type: 'pager'; pages: PagerPage[]; value?: string; sticky?: boolean; onChange?: PageChange<string> }
    | { type: 'input'; title?: string; value?: string; placeholder?: string; kind?: 'text' | 'number' | 'password' | 'multiline'; onChange?: PageChange<string>; onSubmit?: PageChange<string> }
    | { type: 'search'; value?: string; placeholder?: string; onChange?: PageChange<string>; onSubmit?: PageChange<string> }
    | { type: 'switch'; title: string; detail?: string; icon?: Icon; value?: boolean; enabled?: boolean; onChange?: PageChange<boolean> }
    | { type: 'select'; title: string; detail?: string; icon?: Icon; options: PageOption[]; value?: PageOption['value']; enabled?: boolean; onChange?: PageChange<any> }
    | { type: 'slider'; title: string; detail?: string; value?: number; min?: number; max?: number; step?: number; unit?: string; enabled?: boolean; onChange?: PageChange<number> }
    | { type: 'divider' }
    | { type: 'space'; size?: number }
    | { type: 'empty'; title: string; detail?: string; icon?: Icon; button?: PageButton }
    /** 页面最上面的大图 */
    | {
        type: 'hero'; title: string; detail?: string; facts?: string[]; description?: string; coverUrl?: string | null; backdropUrl?: string | null
        icon?: Icon; shape?: 'square' | 'round' | 'wide'; buttons?: PageButton[]
      }
    /** 折线和面积图用 series，最多 6 条；环形图用 items，最多 24 块。center 是环形图中间的字 */
    | {
        type: 'chart'; kind?: 'line' | 'area' | 'donut'; series?: { title?: string; values: number[]; color?: PageColor }[]
        items?: { title: string; value: number; label?: string; color?: PageColor }[]; labels?: string[]
        height?: number; min?: number; max?: number; unit?: string; legend?: boolean; center?: string
      }
    | ({ type: 'icon'; icon: Icon; size?: number; color?: PageColor; title?: string; style?: PageStyle } & PageAction)
    /** 一格一块。columns 不写时按 minWidth 算，默认 160 */
    | { type: 'grid'; items: PageBlocks; columns?: number; minWidth?: number; gap?: number }
    /** 自由排版。title 是读屏念的名字，bleed 是一直画到屏幕两边，scroll 是横排放不下时能左右滑 */
    | ({
        type: 'view'; layout?: 'column' | 'row' | 'stack' | 'flow'; items?: PageBlocks; style?: PageStyle; title?: string
        animate?: boolean; bleed?: boolean; scroll?: boolean; onLongClick?(page: Page): unknown
      } & PageAction)
  )

  interface BarButton {
    id: string
    /** 首页、媒体库、探索页、播放页，或者歌单、专辑和歌手详情页的顶栏 */
    place: 'home.top' | 'library.top' | 'explore.top' | 'player.top' | 'playlist.top' | 'album.top' | 'artist.top' | (string & {})
    title: string
    icon?: Icon
    /** true 是一个点，也可以是数字或很短的文字 */
    badge?: boolean | number | string | null
    /** 点了打开自己的哪一页，不写时运行 onClick */
    page?: string
    params?: Record<string, Json>
    /** 播放页上的收到正在放的歌，详情页上的收到是哪一个，其他位置没有 */
    onClick?(about?: any): unknown
  }

  interface PageTab {
    /** 省略时是页面的 id */
    id?: string
    place: 'library' | 'explore' | (string & {})
    page: string
    /** 省略时是页面的标题 */
    title?: string
    icon?: Icon
    params?: Record<string, Json>
    /** 代替应用给你的音源画的那一页。标签的位置、登录提示和往歌单里加歌都不变 */
    source?: boolean
  }

  /** 首页的一部分。音源模组放在首页的，编号以 mod: 开头 */
  type HomeSectionId = 'continue' | 'radar' | 'trending' | 'recommended' | 'podcast' | 'bilibili' | 'spotlight' | 'feed' | (string & {})

  interface HomeSpec {
    /** 首页换成自己的哪一页，还要有 ui.page */
    page?: string
    params?: Record<string, Json>
    /** 没写 page 时用：先放这几个，没写到的跟在后面 */
    order?: HomeSectionId[]
    /** 没写 page 时用：不显示这几个。不能把首页藏空 */
    hidden?: HomeSectionId[]
  }

  interface HomeSection {
    id: HomeSectionId
    /** 设置里显示的名字 */
    title: string
    /** 用户有没有开着它 */
    visible: boolean
  }

  interface Card {
    /** 省略时由 place 和 page 决定。用同一个 id 再调用一次就换掉它 */
    id?: string
    /** player 在播放页的更多菜单里 */
    place: 'home' | 'library' | 'explore' | 'player' | 'playlist' | 'album' | 'artist' | 'settings' | (string & {})
    /** 显示自己的哪一页，只取开头几块。详情页和播放页把说的是哪一个放进参数，名字是 playlist、album、artist 或 song */
    page: string
    params?: Record<string, Json>
    /** 写在卡片上面，点它打开整页。省略时没有这一行 */
    title?: string
  }

  interface Api {
    /** 应用支持的最高接口级别 */
    readonly api: number
    readonly app: { readonly version: string; readonly language: string }
    readonly mod: { readonly id: string; readonly name: string; readonly version: string }
    /** 这个版本的应用有没有某项能力 */
    has(feature: Feature | (string & {})): boolean
    /** 返回取消订阅的函数 */
    on<K extends keyof Events>(event: K, listener: (value: Events[K]) => unknown): () => void
    hook<K extends keyof Hooks>(name: K, handler: Hooks[K]): void
    readonly source: {
      (definition: Source): void
      /** 在 url 里抛出它，说明这首歌为什么不能放。只写一句话也行 */
      refused(refusal: string | Refusal): Error
    }
    menu(item: MenuItem): void
    menu<T extends keyof Targets>(item: TargetedMenuItem<T>): void
    /** 听播放页上的手势，或者由你接手 */
    gesture(definition: Gesture): void
    /** 最多 10 件。应用没开着时错过的，下次打开补做一次 */
    every(task: Task): void
    /** 只在应用开着时有效。请求在 20 秒内要有回答 */
    readonly server: {
      /** 每个模组一个端口，再调用一次就换成新的 */
      listen(server: Server): void
      stop(): void
      /** 没有开放端口时是 null */
      address(): Promise<ServerAddress | null>
      /** 返回发给了几个连接 */
      push(channel: string, data: unknown): Promise<number>
    }
    readonly http: { fetch(url: string, options?: RequestOptions): Promise<Response> }
    /** 取 i18n 文件夹里写好的文字，跟着界面语言走。{name} 换成 values.name，键没有写过时原样返回 */
    t(key: string, values?: Record<string, unknown>): string
    /** 模组包里的文件。路径从包的根目录算起，用到时才读，每次最多 4 MB */
    readonly assets: {
      list(folder?: string): string[]
      has(path: string): boolean
      text(path: string): Promise<string>
      json(path: string): Promise<any>
      /** 图片、声音和字体用这个 */
      bytes(path: string): Promise<Uint8Array>
    }
    /** 一共 1 MB，卸载时删除 */
    readonly storage: {
      get(key: string): Promise<any>
      set(key: string, value: Json | undefined): Promise<void>
      remove(key: string): Promise<void>
      keys(): Promise<string[]>
    }
    readonly settings: {
      get(key: string): any
      all(): Record<string, boolean | number | string>
      onChange(listener: (values: Events['settings.changed']) => unknown): () => void
      /** 用户点了 type 是 button 的设置项 */
      onClick(key: string, handler: () => unknown): void
      /** 请用户打开一个 type 是 switch 的设置项，返回它现在是不是开着。规则和 permissions.request 一样 */
      request(key: string, reason?: string): Promise<boolean>
    }
    readonly permissions: {
      /** granted 开着，denied 关着，blocked 关着而且用户选了不再提示。不会打扰用户 */
      state(id: Permission): Promise<'granted' | 'denied' | 'blocked'>
      /**
       * 请用户打开一项清单里写过的权限，返回它现在是不是开着。reason 是给用户看的理由，最多 120 个字。
       * 只有用户正在等你时才会弹出来，事件、钩子和定时任务里直接返回 false
       */
      request(id: Permission, reason?: string): Promise<boolean>
    }
    readonly account: {
      /** 登录或续期时存下的 session，没有登录时是 null */
      session(): Promise<any>
      state(): Promise<Account | null>
      /** 换掉账号卡片上的内容，没写的几项不变。没有登录时抛出错误 */
      update(card: AccountCard): Promise<void>
      /** 立即续期，返回新的 session */
      renew(): Promise<any>
      /** 带着有效的 session 做一件事，失效时续期再重做一次 */
      use<T>(run: (session: any) => T | Promise<T>): Promise<T>
      /** throw 它，应用会续期再重试。create、add、remove、rename、delete、comment 和 played 可能已经写了一部分，只续期不重做 */
      expired(message?: string): ModError
    }
    /** 用户在应用里登录的内置平台账号。模组拿不到登录信息 */
    readonly platform: {
      list(): Promise<Platform[]>
      playlists(platform: PlatformId): Promise<PlatformPlaylist[]>
      songs(platform: PlatformId, playlistId: string): Promise<Song[]>
      search(platform: PlatformId, query: string): Promise<Song[]>
      /** 一次最多 200 首，没找到的是 null。一组里没查成的是 FailedMatch，一首都没查成时抛出错误 */
      match(platform: PlatformId, song: Song): Promise<Match | null>
      match(platform: PlatformId, songs: Song[] | Queue): Promise<(Match | FailedMatch | null)[]>
      /** 返回新歌单的 id */
      create(platform: PlatformId, title: string): Promise<string>
      /** 只收这个平台的歌，返回加进去的数量，中途被拒绝时会比给的少 */
      add(platform: PlatformId, playlistId: string, songs: Songs): Promise<number>
      /** 只能在用户点了菜单或按钮以后用，每次都要用户确认。每一首都要在用户自己的这个歌单里 */
      remove(platform: PlatformId, playlistId: string, songs: Songs): Promise<number>
      /** 取消喜欢只能在用户点了菜单或按钮以后用，每次都要用户确认 */
      setLiked(platform: PlatformId, song: Song, liked: boolean): Promise<void>
      /** 这个平台能读哪几样，collections 和 tracks 的 what 从里面选 */
      offers(platform: PlatformId): Promise<string[]>
      /** 账号里收藏的、关注的和推荐的，只读。读不完整时抛出错误 */
      collections(platform: PlatformId, what: 'playlists' | 'albums' | 'artists' | 'recommended'): Promise<Collection[]>
      tracks(platform: PlatformId, what: 'daily' | 'cloud' | 'later'): Promise<Song[]>
      /** collections 或 neri.library.saved 给出的歌单或专辑里的歌 */
      songsOf(collection: CollectionKey): Promise<Song[]>
      song(platform: PlatformId, id: string): Promise<Song | null>
      lyrics(song: Pick<Song, 'source' | 'id'>): Promise<CurrentLyrics | null>
    }
    /** 用户的收听记录，只读 */
    readonly history: {
      summary(range?: HistoryRange): Promise<HistorySummary>
      /** 每首歌每天一条，最近的在前 */
      records(query?: HistoryQuery): Promise<Listing<PlayedRecord>>
      songs(query?: HistoryQuery): Promise<Listing<PlayedSong>>
      artists(query?: HistoryQuery): Promise<Listing<PlayedGroup>>
      albums(query?: HistoryQuery): Promise<Listing<PlayedGroup>>
      days(query?: HistoryQuery): Promise<Listing<PlayedDay>>
      /** 没听过的是 null，最多 500 首 */
      of(song: Song | SongInput): Promise<Plays | null>
      of(songs: (Song | SongInput)[] | Queue): Promise<(Plays | null)[]>
    }
    /** 下载到手机上的歌。模组拿不到文件的位置 */
    readonly downloads: {
      list(query?: PageQuery & { query?: string }): Promise<DownloadPage>
      has(song: Song | SongInput): Promise<boolean>
      has(songs: (Song | SongInput)[] | Queue): Promise<boolean[]>
      /** 跳过已经下载的，返回开始下载的数量。最多 200 首，只能在用户点了以后用，每次都要用户确认 */
      start(songs: Songs): Promise<number>
      /** 返回删掉的数量。最多 500 首，只能在用户点了以后用，每次都要用户确认 */
      delete(songs: Songs): Promise<number>
    }
    /** 一页一页读到底：neri.collect((after) => neri.history.songs({ after })) */
    collect<T>(read: (after: number | undefined) => Promise<Listing<T>>): Promise<T[]>
    readonly songs: {
      /** 不联网，candidates 最多 200 首 */
      closest(song: Song | SongInput, candidates: (Song | SongInput)[]): Promise<{ index: number; score: number; sure: boolean } | null>
    }
    readonly player: {
      current(): Promise<PlayerState>
      queue(): Promise<Queue>
      /** 没有歌时是 null */
      lyrics(): Promise<CurrentLyrics | null>
      play(): Promise<void>
      pause(): Promise<void>
      toggle(): Promise<void>
      next(): Promise<void>
      previous(): Promise<void>
      seek(positionMs: number): Promise<void>
      setRepeat(mode: RepeatMode): Promise<void>
      setShuffle(enabled: boolean): Promise<void>
      /** 0.25 到 4 */
      setSpeed(speed: number): Promise<void>
      /** 自己音源的无限漫游，放完了接着挑。给一首歌就从它开始放相近的。没登录或者音源没有 radio、similar 时报错。
       * 没有读取媒体库的权限时，只能给应用交给过模组的歌（整首原样交回）、内置平台的歌和自己音源的歌 */
      startRadio(song?: Song | SongInput | null): Promise<void>
      /** 结束自己音源的漫游，用户在菜单里打开的也算，正在放的歌不停。放的是别的漫游时什么也不做 */
      stopRadio(): Promise<void>
      radio(): Promise<'off' | 'starting' | 'playing'>
      /** 换掉播放队列，从第 index 首开始播放 */
      playSongs(songs: Songs, index?: number): Promise<void>
      /** next 为 true 时排在正在播放的后面，否则加到最后。返回加进去的数量 */
      enqueue(songs: Songs, options?: { next?: boolean }): Promise<number>
      skipTo(index: number): Promise<void>
      /** 媒体音量，0 到 1，和音量键调的是同一个 */
      volume(): Promise<number>
      /** 调高时每秒最多加一小格。返回调完以后的音量 */
      setVolume(value: number): Promise<number>
    }
    /** 处理正在播放的声音，由应用在底层计算 */
    readonly audio: {
      /** 声明一条效果链，最多 16 个环节，其中混响最多 2 个。重启以后仍然有效 */
      chain(nodes: AudioNode[] | AudioNode): void
      /** 平滑地改一个环节，不保存 */
      set(id: string, params: { [param: string]: number | boolean | string | undefined }): Promise<void>
      clear(): void
      state(): Promise<AudioState>
      /** 听正在播放的声音，返回停止的函数。只想画出来的话，用着色器里的 `uniform shader spectrum;`，不需要脚本。处理完一帧才有下一帧，处理得慢只会少收到几帧。同时只能有一处在听 */
      listen(options: SoundOptions, listener: (frame: SoundFrame) => void | Promise<void>): () => void
      listen(listener: (frame: SoundFrame) => void | Promise<void>): () => void
      listenState(): Promise<SoundState>
    }
    /** 用户的本地歌单，还有收藏在媒体库里的歌单、专辑和歌手 */
    readonly library: {
      playlists(): Promise<LibraryPlaylist[]>
      songs(playlistId: string): Promise<Song[]>
      isFavorite(song: Song | SongInput): Promise<boolean>
      /** 收藏和网易云双向同步时，取消收藏等于在账号里取消喜欢，只能在用户点了以后用，而且要用户确认。remove 收藏里的歌也一样 */
      setFavorite(song: Song | SongInput, favorite: boolean): Promise<void>
      /** 返回新歌单的 id */
      create(title: string, songs?: Songs): Promise<string>
      /** 返回真正加进去的数量，已有的不会重复 */
      add(playlistId: string, songs: Songs): Promise<number>
      remove(playlistId: string, songs: Songs): Promise<void>
      /** 返回最后用的名字，太长会截短，重名会加数字 */
      rename(playlistId: string, title: string): Promise<string>
      /** 给的歌排到最前，没提到的跟在后面 */
      reorder(playlistId: string, songs: Songs): Promise<void>
      /** 只能在用户点了以后用，每次都要用户确认 */
      delete(playlistId: string): Promise<void>
      saved(kind?: CollectionKind): Promise<Collection[]>
      isSaved(collection: CollectionKey): Promise<boolean>
      /** 收藏时记下的歌，不联网 */
      savedSongs(collection: CollectionKey): Promise<Song[]>
      /** 收藏歌单和专辑还要有 platform.read */
      save(collection: CollectionInput): Promise<void>
      unsave(collection: CollectionKey): Promise<void>
    }
    readonly ui: {
      toast(message: string): Promise<void>
      /**
       * 得到它是怎么没的：点了按钮、划掉了或者应用没开在眼前、时间到了。
       * 一个模组最多排 4 条，每小时最多 120 条，超过时报错
       */
      snackbar(definition: string | Snackbar): Promise<'action' | 'dismissed' | 'timeout'>
      /**
       * 用户关掉时得到 null。dialog、copy、open、share 和 show 只能在用户点了这个模组的菜单、按钮或者做了它接手的手势以后用，
       * 动作结束一分钟后或用户关掉弹窗以后就不能再用
       */
      dialog(definition: string | Dialog): Promise<any>
      /**
       * 进度弹窗，马上返回。点的那次动作做完、模组停下，或者一分钟没有更新时自动关掉，
       * 所以要等的事情一定要写 await。一个模组同时只有一个，再开一个会换掉前一个
       */
      progress(definition: string | Progress): ProgressHandle
      copy(text: string): Promise<void>
      /** 先给用户看网址，返回用户有没有同意 */
      open(url: string): Promise<boolean>
      share(text: string): Promise<void>
      /**
       * 触感的名字，一下接一下的几个，一条曲线，毫秒数，或者 [震, 停, 震…] 各多少毫秒，不写是 click。
       * 一次最多 16 下，真正在震的最长 1 秒，连同停顿最长 2 秒。返回有没有震，用户关掉了震动或者震得太多时是 false
       */
      vibrate(pattern?: Feel | Vibration | (Feel | Exclude<Vibration, { curve: CurvePoint[] }>)[] | number | number[]): Promise<boolean>
      /** 这台手机能震出什么。不看也能用，应用会挑最接近的 */
      haptics(): Promise<Haptics>
      /**
       * 响一下包里的短提示音，例如 'assets/bell.ogg'。跟着手机的提示音音量走，不打断正在放的歌。
       * 最长 10 秒、最大 1 MB，volume 从 0 到 1。返回有没有响，手机静音或者响得太多时是 false
       */
      sound(path: string, options?: { volume?: number }): Promise<boolean>
      /** 打开应用自己的一页：播放页、全屏封面、歌词或播放队列。没有在放歌时什么也不做 */
      show(page: 'player' | 'cover' | 'lyrics' | 'queue'): Promise<void>
      /** 传 null 取消 */
      background(definition: Background | null): void
      /** 同一个 id 再次调用会覆盖，传 null 取消 */
      effect(id: string, definition: Effect | null): void
      /** 换歌时封面怎样过渡：样式的名字，或者自己写的一张表。传 null 恢复 */
      coverMotion(motion: CoverStyle | CoverMotion | null): void
      /** language 可以是 zh、zh-TW、en、ja 这样的标签，或者表示所有语言的 * */
      text(language: string, entries: Record<string, string>): void
      /** 传 null 恢复应用自己的图标 */
      icon(slot: IconSlot | (string & {}), definition: Icon | null): void
      /** '#RRGGBB' 或 Theme，传 null 恢复用户选的主题色 */
      theme(value: string | Theme | null): void
      /** 由应用按当天日期挑选，到了那天不需要运行模组。再次调用会整个替换 */
      schedule(looks: ScheduledLook[]): void
      /** 登记一个页面。用户从按钮、标签或者模组详情里打开 */
      page<P extends object = Record<string, any>>(definition: PageSpec<P>): void
      /** 打开自己的一页。应用不在前台时什么也不做 */
      openPage(page: string, params?: Record<string, Json>): Promise<void>
      /** 用同一个 id 再调用一次就换掉它。返回的函数用来收回按钮 */
      button(definition: BarButton): () => void
      /** 把一个页面放进媒体库或探索页，成为一个标签。返回的函数用来收回 */
      tab(definition: PageTab): () => void
      /** 把首页换成自己的一页，或者只调整各部分的先后。写页面的 id 也行，传 null 还回去。用户随时能换回应用自己的首页 */
      home(definition: HomeSpec | string | null): void
      /** 首页现在有哪些部分，关掉的也在里面 */
      homeSections(): Promise<HomeSection[]>
      /** 在首页、歌单页这些地方放一块自己的页面。看得见时才载入，没有内容时不占地方。返回的函数用来收回 */
      card(definition: Card): () => void
    }
    readonly crypto: {
      md5(data: Data): string
      sha1(data: Data): string
      sha256(data: Data): string
      sha512(data: Data): string
      hmacSha256(key: Data, data: Data): string
      hmac(algorithm: 'md5' | 'sha1' | 'sha256' | 'sha512', key: Data, data: Data): string
      /** publicKey 可以是整段 PEM。padding 默认 pkcs1，oaep 使用 SHA-1 */
      rsaEncrypt(publicKey: string, data: Data, padding?: 'pkcs1' | 'oaep' | 'none'): Uint8Array
      /** mode 形如 aes-128-cbc，后一段可以是 cbc、ecb、ctr 或 gcm。gcm 的校验值接在密文后面 */
      aesEncrypt(mode: string, data: Data, key: Data, iv?: Data | null): Uint8Array
      aesDecrypt(mode: string, data: Data, key: Data, iv?: Data | null): Uint8Array
      randomBytes(size: number): Uint8Array
    }
    readonly bytes: {
      from(text: Data, encoding?: Encoding): Uint8Array
      toString(data: Data, encoding?: Encoding): string
    }
    readonly zlib: {
      inflate(data: Data): Uint8Array
      deflate(data: Data): Uint8Array
    }
  }
}

declare const neri: Neri.Api

declare const console: Record<'log' | 'info' | 'debug' | 'warn' | 'error' | 'trace' | 'group' | 'groupEnd', (...values: unknown[]) => void>
declare function setTimeout(callback: (...args: any[]) => void, delay?: number, ...args: any[]): number
/** 间隔最短 250 毫秒 */
declare function setInterval(callback: (...args: any[]) => void, delay?: number, ...args: any[]): number
declare function clearTimeout(id: number): void
declare function clearInterval(id: number): void
declare function atob(text: string): string
declare function btoa(text: string): string

declare class URLSearchParams {
  constructor(init?: string | Record<string, string> | [string, string][])
  get(name: string): string | null
  getAll(name: string): string[]
  has(name: string): boolean
  set(name: string, value: string): void
  append(name: string, value: string): void
  delete(name: string): void
  toString(): string
}

declare class URL {
  constructor(address: string, base?: string)
  readonly href: string
  protocol: string
  readonly host: string
  hostname: string
  port: string
  pathname: string
  search: string
  hash: string
  readonly origin: string
  readonly searchParams: URLSearchParams
  toString(): string
}

declare class TextEncoder {
  encode(text?: string): Uint8Array
}

declare class TextDecoder {
  constructor(encoding?: string)
  decode(data?: ArrayBuffer | ArrayBufferView): string
}

// 模组包里的文件：import look from './looks/wave.agsl' 得到文字，.json 得到解析好的内容
declare module '*.agsl' { const text: string; export default text }
declare module '*.glsl' { const text: string; export default text }
declare module '*.html' { const text: string; export default text }
declare module '*.css' { const text: string; export default text }
declare module '*.svg' { const text: string; export default text }
declare module '*.txt' { const text: string; export default text }
declare module '*.json' { const value: any; export default value }
