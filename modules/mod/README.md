[English](#english) | [中文](#中文)

# 模组 / Mods

## 中文

`:mod` 运行用户安装的模组脚本，并保证它们只能做用户允许的事。写模组请看 [docs/mod](../../docs/mod/README.md)，设计理由和实测数据见 [docs/architecture/mod-system.md](../../docs/architecture/mod-system.md)。

- 界面、设置页和播放器接入在 `:app`
- 这里不依赖任何平台模块，网易云、QQ 音乐等平台的搜索由宿主通过接口提供

### 结构

- 源码：`src/main/java/moe/ouom/neriplayer/mod`
- `manifest`：读脚本开头的清单，定义权限和模组能登记的内容
- `pack`：由几个文件组成的模组：读写 ZIP，核对路径、大小和摘要，取翻译
- `engine`：QuickJS 的 JNI 封装；C 代码在 `src/main/cpp`，QuickJS-ng 在 `src/main/cpp/third_party`
- `sandbox`：独立进程里运行脚本的一侧，不含任何权限判断
- `runtime`：主进程这一侧的会话、超时、闲置关闭和日志
- `broker`：核对权限，代模组联网和存取数据。**所有权限都只在这里判断**
- `consent`：权限或选项关着时，决定要不要问用户，记住问过几次
- `store`：安装信息、脚本文件和动效试运行记录
- `audio`：把模组的歌曲、播放地址和歌词转换成应用的模型，兼容洛雪音源
- `ui`：把各个模组的背景、动效、图标、主题色和文字合成一份
- `authoring`：写模组时用到的补全、检查、起点、图标和给 AI 的提示词。只处理文字，不运行脚本
- 脚本里的 `neri` 和 `lx` 对象、自带模组、起点、类型声明和示例与 iOS、桌面端共用，在子模块 [`np-submodule/NeriPlayer-Core/mod`](https://github.com/cwuom/NeriPlayer-Core/tree/main/mod)

### 改动须知

- 第 1 级接口只增不改，公开的名字登记在 `src/test/resources/api-level-1.txt`，删掉任何一行测试都会失败
- 新增能力要先在 NeriPlayer-Core 改 `neri.js` 的 `FEATURES`、`neri-mod.d.ts`、补全用的 `api.json` 并加一个示例，合并后在这里移动子模块，再改 `docs/mod/guide.md`
- 新增权限时要在 `ModPermission` 里登记，并在 `:app` 的 `ModPermissionText` 写一句用户看得懂的说明
- 新建模组的起点在 Core 的 `mod/assets/mod/starters`，每个一个文件夹。由几个文件组成的要在 `files.json` 里列出来，漏了测试会失败。`//zh `、`//en ` 开头的行和 `{{中文|English}}` 按界面语言留下一种
- 自带模组以 `neri.` 开头，在 `BundledMods.IDS` 登记顺序

### 测试

```bash
./gradlew :mod:testDebugUnitTest :mod:lintDebug
```

测试在电脑上用同一份 C 代码编译出引擎再运行，需要本机有 `cmake` 和 C 编译器；没有时相关用例会跳过。

## English

`:mod` runs the mod scripts that users install and makes sure they can only do what the user allowed. To write a mod, see [docs/mod](../../docs/mod/README_EN.md). For the design rationale and measurements, see [docs/architecture/mod-system_EN.md](../../docs/architecture/mod-system_EN.md).

- Pages, settings and player integration live in `:app`
- Nothing here depends on a platform module. Searching NetEase, QQ Music and others is supplied by the host through an interface

### Layout

- Sources: `src/main/java/moe/ouom/neriplayer/mod`
- `manifest`: reads the header of a script and defines permissions and everything a mod can register
- `pack`: mods made of several files: reads and writes ZIPs, checks paths, sizes and digests, and finds translations
- `engine`: the JNI wrapper around QuickJS. C code is in `src/main/cpp`, QuickJS-ng in `src/main/cpp/third_party`
- `sandbox`: the side that runs scripts in a separate process. It makes no permission decisions
- `runtime`: sessions, timeouts, idle shutdown and logs on the main-process side
- `broker`: checks permissions, and performs requests and storage for mods. **Permissions are decided here and nowhere else**
- `consent`: decides whether to ask the user about a permission or option that is off, and remembers how often it did
- `store`: installation records, script files and the ledger of effects on trial
- `audio`: converts songs, stream addresses and lyrics from mods into the app's models, including LX Music sources
- `ui`: merges backgrounds, effects, icons, theme colors and texts from all mods
- `authoring`: completion, checks, starting points, icons and the prompt for an AI. It works on text only and runs no script
- The `neri` and `lx` objects seen by scripts, the bundled mods, starting points, type declarations and examples are shared with iOS and the desktop app, in the submodule [`np-submodule/NeriPlayer-Core/mod`](https://github.com/cwuom/NeriPlayer-Core/tree/main/mod)

### Before you change something

- API level 1 only grows. Public names are recorded in `src/test/resources/api-level-1.txt`, and removing a line fails the tests
- A new capability starts in NeriPlayer-Core with `FEATURES` in `neri.js`, `neri-mod.d.ts`, `api.json` for completion and an example. After the merge, move the submodule here and update `docs/mod/guide.md`
- A new permission goes into `ModPermission`, with a sentence users can understand in `ModPermissionText` in `:app`
- Starting points of the New mod page are folders in `mod/assets/mod/starters` of Core. Those with several files are listed in `files.json`, and a test fails when one is missing there. Of lines that begin with `//zh ` or `//en ` and of `{{中文|English}}` only one language is kept
- Bundled mods start with `neri.` and are listed in `BundledMods.IDS`

### Tests

```bash
./gradlew :mod:testDebugUnitTest :mod:lintDebug
```

The tests build the engine from the same C code on your computer, which needs `cmake` and a C compiler. Without them the affected cases are skipped.
