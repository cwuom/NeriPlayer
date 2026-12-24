/**
 * @neri 1
 * @id starter.sound
 * @name 声音效果
 * @name:en Sound effects
 * @description 调整正在播放的声音：低音、混响和音量起伏
 * @description:en Shapes the sound that is playing: bass, reverb and dynamics
 * @color #2E8B7A
 * @icon M4 9H6V15H4ZM8 5H10V19H8ZM12 8H14V16H12ZM16 3H18V21H16ZM20 10H22V14H20Z
 * @permission audio.effects
 * @setting {"key":"bass","type":"slider","title":"%bass%","min":-6,"max":9,"step":0.5,"default":3}
 * @setting {"key":"room","type":"slider","title":"%room%","min":0,"max":0.6,"step":0.05,"default":0.15}
 * @setting {"key":"even","type":"switch","title":"%even%","default":false}
 * @result 播放时声音马上变化，设置里的滑块拖到哪里就是什么效果
 * @result:en The sound changes at once while music plays, and follows the sliders in the settings
 * @needs USB 独占输出时默认不处理声音
 * @needs:en With exclusive USB output the sound is left alone by default
 */

import { nodes } from './lib/nodes.js'

//zh 由应用计算声音，脚本只交代要经过哪些环节，不用一直运行
//en The app computes the sound. The script only says which nodes it passes, and does not keep running
const apply = () => neri.audio.chain(nodes(neri.settings.all()))

apply()
neri.settings.onChange(apply)
