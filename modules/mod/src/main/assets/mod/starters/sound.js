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
 * @setting {"key":"bass","type":"slider","title":"低音","title:en":"Bass","min":-6,"max":9,"step":0.5,"default":3}
 * @setting {"key":"room","type":"slider","title":"空间感","title:en":"Room","min":0,"max":0.6,"step":0.05,"default":0.15}
 * @setting {"key":"even","type":"switch","title":"让轻的地方也听得清","title:en":"Bring up the quiet parts","default":false}
 * @result 播放时声音马上变化，设置里的滑块拖到哪里就是什么效果
 * @result:en The sound changes at once while music plays, and follows the sliders in the settings
 * @needs USB 独占输出时默认不处理声音
 * @needs:en With exclusive USB output the sound is left alone by default
 */

function apply() {
  const { bass, room, even } = neri.settings.all()
  //zh 声音从上到下经过每一环，由应用计算，脚本不用一直运行。
  //en The sound passes through the nodes from top to bottom. The app computes them, the script does not keep running.
  neri.audio.chain([
    //zh TODO: 换成你想要的环节，按 Ctrl+空格或点“接口”能看到全部种类
    //en TODO: use the nodes you want, completion and the API page list every kind
    { type: 'lowshelf', id: 'bass', frequency: 110, gain: bass },
    { type: 'compressor', id: 'even', threshold: -30, ratio: 2.5, makeup: 5, enabled: even },
    //zh mix 是效果声占多少，0 是原来的声音，1 是全部处理过的
    //en mix is how much of the effect is heard, 0 is the untouched sound and 1 only the processed one
    { type: 'reverb', id: 'room', decay: 1.1, size: 0.4, mix: room },
  ])
}

apply()
neri.settings.onChange(apply)
