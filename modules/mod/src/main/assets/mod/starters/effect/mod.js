/**
 * @neri 1
 * @id starter.effect
 * @name 播放页动效
 * @name:en Player effect
 * @description 用着色器在播放页上画动效，需要 Android 13
 * @description:en Draws an effect over the player with a shader. Needs Android 13
 * @color #3BA7C4
 * @icon M11 2H13V8H11ZM11 16H13V22H11ZM2 11H8V13H2ZM16 11H22V13H16ZM5.600 4.200L9.200 7.800L7.800 9.200L4.200 5.600ZM14.800 16.200L16.200 14.800L19.800 18.400L18.400 19.800Z
 * @permission ui.effect
 * @setting {"key":"alpha","type":"slider","title":"%alpha%","min":0.1,"max":1,"step":0.1,"default":0.5}
 * @result 播放页上多一道慢慢移动的光
 * @result:en A slowly moving light on the player page
 * @needs Android 13 或更新的手机
 * @needs:en A phone with Android 13 or later
 * @needs 会一点 GLSL 更好，不会也可以先改数字看效果
 * @needs:en Some GLSL helps, but you can start by changing the numbers
 */

import shader from './looks/light.agsl'

//zh slot 决定画在哪里：player.overlay 最上层，player.backdrop 封面后面，player.cover 封面上
//en slot decides where to draw: player.overlay on top, player.backdrop behind the cover, player.cover on it
const apply = () => neri.ui.effect('main', { slot: 'player.backdrop', shader, alpha: neri.settings.get('alpha') })

apply()
neri.settings.onChange(apply)
