/**
 * NeriPlayer 模组接口，第 1 级
 *
 * 只用于编辑器补全和类型检查，不参与运行。把这个文件放在脚本旁边，再新建一个 jsconfig.json：
 *   { "compilerOptions": { "checkJs": true, "lib": ["ES2023"], "types": [] }, "include": ["*.js", "neri-mod.d.ts"] }
 */

declare namespace Neri {
  /** 能力的名字，用 neri.has() 查询 */
  type Feature =
    | 'player.track' | 'player.state' | 'settings.changed'
    | 'playback.resolve' | 'lyrics.load' | 'search.results'
    | 'source.search' | 'source.url' | 'source.lyric' | 'source.playlists' | 'source.playlist' | 'source.explore'
    | 'source.login' | 'menu' | 'ui.background' | 'ui.effect' | 'ui.text' | 'ui.icon' | 'ui.schedule' | 'ui.toast'
    | 'http' | 'storage' | 'settings' | 'player.control' | 'crypto' | 'bytes' | 'zlib'

  /** 写在清单里的 @permission */
  type Permission =
    | 'network' | 'network.lan' | 'storage' | 'source' | 'account' | 'player.read' | 'player.control'
    | 'playback.modify' | 'lyrics.modify' | 'search.modify'
    | 'ui.menu' | 'ui.toast' | 'ui.background' | 'ui.effect' | 'ui.icon' | 'ui.text'

  type Quality = 'standard' | 'high' | 'lossless' | 'hires'

  type Json = null | boolean | number | string | Json[] | { [key: string]: Json | undefined }

  /** 清单里的一条 @setting */
  interface Setting {
    key: string
    type: 'switch' | 'select' | 'slider' | 'text'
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
    album?: string
    durationMs?: number
    /** 主机必须在联网名单里，否则不显示 */
    coverUrl?: string | null
  }

  interface PlaylistInput {
    id: string | number
    title: string
    description?: string
    coverUrl?: string | null
    songCount?: number
  }

  type SongPage = SongInput[] | { items: SongInput[]; hasMore?: boolean }

  type ExploreSection =
    | { title: string; type?: 'playlists'; items: PlaylistInput[] }
    | { title: string; type: 'songs'; items: SongInput[] }

  interface Stream {
    url: string
    /** 备用地址，第一个打不开时依次尝试 */
    urls?: string[]
    /** 播放器请求这个地址时附加的请求头 */
    headers?: Record<string, string>
    mimeType?: string
    /** 实际给出的音质，省略时视为用户要的音质 */
    quality?: Quality
    durationMs?: number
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

  interface Source {
    /** 显示在探索页、媒体库和登录页上的名字 */
    name: string
    /** 支持的音质。省略表示应用要什么就直接传给 url() */
    qualities?: Quality[]
    login?: {
      hint?: string
      fields: LoginField[]
      submit(values: Record<string, string>): Promise<{ name: string; session?: Json }> | { name: string; session?: Json }
      logout?(): unknown
    }
    search?(query: string, page: number): Promise<SongPage> | SongPage
    url?(song: Song, quality: Quality): Promise<string | Stream> | string | Stream
    lyric?(song: Song): Promise<string | Lyrics | null | undefined> | string | Lyrics | null | undefined
    playlists?(): Promise<PlaylistInput[]> | PlaylistInput[]
    playlist?(id: string, page: number): Promise<SongPage> | SongPage
    explore?(): Promise<ExploreSection[]> | ExploreSection[]
  }

  interface PlayerState {
    song: Song | null
    playing: boolean
    positionMs: number
  }

  interface Events {
    /** 换歌 */
    'player.track': PlayerState
    /** 播放或暂停 */
    'player.state': PlayerState
    /** 用户改了模组设置，参数是全部设置 */
    'settings.changed': Record<string, boolean | number | string>
  }

  type Answer<T> = T | null | undefined | Promise<T | null | undefined>

  /** 返回 undefined 或 null 表示不改 */
  interface Hooks {
    'playback.resolve'(input: { song: Song; quality: Quality; reason: 'play' | 'unavailable' }): Answer<string | Stream>
    'lyrics.load'(input: { song: Song; kind: 'original' | 'translation' | 'romanization'; lyric: string }): Answer<string | { lyric: string }>
    'search.results'(input: { source: string; query: string; items: Song[] }): Answer<Song[] | { items: Song[] }>
  }

  interface RequestOptions {
    method?: string
    headers?: Record<string, string>
    /** 对象会转成 JSON，并补上 Content-Type */
    body?: string | ArrayBuffer | ArrayBufferView | { [key: string]: Json | undefined } | Json[]
    /** 毫秒，默认 15000，最多 60000 */
    timeout?: number
    /** 按二进制读取，用 bytes() 取内容 */
    binary?: boolean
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
  }

  type Data = string | number[] | ArrayBuffer | ArrayBufferView
  type Encoding = 'utf8' | 'hex' | 'base64' | 'latin1'

  /**
   * 权限不足时抛出的错误带有 code，值是 "denied:" 加权限名；请求被取消时是 "aborted"
   */
  interface ModError extends Error {
    code?: string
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
    source(definition: Source): void
    menu(item: { id: string; title: string; onClick(song: Song): unknown }): void
    readonly http: { fetch(url: string, options?: RequestOptions): Promise<Response> }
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
    }
    /** login.submit 返回的 session，没有登录时是 null */
    readonly account: { session(): Promise<any> }
    readonly player: {
      current(): Promise<PlayerState>
      play(): Promise<void>
      pause(): Promise<void>
      next(): Promise<void>
      previous(): Promise<void>
      seek(positionMs: number): Promise<void>
    }
    readonly ui: {
      toast(message: string): Promise<void>
      /** 传 null 取消 */
      background(definition: Background | null): void
      /** 同一个 id 再次调用会覆盖，传 null 取消 */
      effect(id: string, definition: Effect | null): void
      /** language 可以是 zh、zh-TW、en、ja 这样的标签，或者表示所有语言的 * */
      text(language: string, entries: Record<string, string>): void
      /** 传 null 恢复应用自己的图标 */
      icon(slot: IconSlot | (string & {}), definition: Icon | null): void
      /** 由应用按当天日期挑选，到了那天不需要运行模组。再次调用会整个替换 */
      schedule(looks: ScheduledLook[]): void
    }
    readonly crypto: {
      md5(data: Data): string
      sha1(data: Data): string
      sha256(data: Data): string
      hmacSha256(key: Data, data: Data): string
      /** mode 形如 aes-128-cbc、aes-256-ecb */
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
