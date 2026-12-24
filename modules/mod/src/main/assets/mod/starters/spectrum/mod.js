/**
 * @neri 1
 * @id starter.spectrum
 * @name 随声音起伏的频谱
 * @name:en Spectrum that follows the sound
 * @description 在播放页底部画出正在播放的频谱，需要 Android 13
 * @description:en Draws the spectrum of the playing sound at the bottom of the player. Needs Android 13
 * @color #5B8DEF
 * @icon M4 10H6V14H4ZM8 6H10V18H8ZM12 3H14V21H12ZM16 8H18V16H16ZM20 11H22V13H20Z
 * @permission ui.effect
 * @setting {"key":"alpha","type":"slider","title":"%alpha%","min":0.1,"max":1,"step":0.1,"default":0.5}
 * @result 播放页底部多一排随声音起伏的细柱
 * @result:en A row of thin bars at the bottom of the player that move with the sound
 * @needs Android 13 或更新的手机
 * @needs:en A phone with Android 13 or later
 */

import shader from './looks/bars.agsl'

//zh 着色器里声明了 uniform shader spectrum，应用就会把正在播放的声音准备好，不用运行脚本
//en The shader declares uniform shader spectrum, so the app prepares the playing sound. The script does not have to run
const apply = () => neri.ui.effect('spectrum', { slot: 'player.backdrop', shader, alpha: neri.settings.get('alpha') })

apply()
neri.settings.onChange(apply)
