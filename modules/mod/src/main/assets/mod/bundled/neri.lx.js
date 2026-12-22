/**
 * @neri 1
 * @id neri.lx
 * @name 洛雪音源
 * @name:en LX Music sources
 * @version 1.0.0
 * @author NeriPlayer
 * @description 导入洛雪音乐的自定义源脚本。网易云的歌放不了时，由它们提供播放地址
 * @description:en Import custom source scripts made for LX Music. They supply playback addresses when NetEase cannot play a song
 * @color #3F7BE0
 * @icon M9.2 17.6a3.2 3.2 0 1 1-2-2.97V5.6a1.4 1.4 0 0 1 1.13-1.37l9.6-1.94A1.4 1.4 0 0 1 19.6 3.66v10.54a3.2 3.2 0 1 1-2-2.97V7.9L9.2 9.6Z
 * @permission network *
 * @permission source
 */

// 这个模组是导入脚本的总开关：在这里关掉它或收回权限，导入的每个脚本都会一起停下。
// 每个洛雪脚本仍然在自己的引擎里运行，互相看不到对方。应用不附带任何音源脚本。
