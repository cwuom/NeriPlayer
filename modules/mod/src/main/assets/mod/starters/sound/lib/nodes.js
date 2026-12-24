//zh 声音从上到下经过每一环，数值来自设置里的滑块
//en The sound passes through the nodes from top to bottom. The numbers come from the sliders in the settings
/** @type {(settings: Record<string, any>) => Neri.AudioNode[]} */
export const nodes = ({ bass, room, even }) => [
  //zh TODO: 换成你想要的环节，按 Ctrl+空格或点“接口”能看到全部种类
  //en TODO: use the nodes you want, completion and the API page list every kind
  { type: 'lowshelf', id: 'bass', frequency: 110, gain: bass },
  { type: 'compressor', id: 'even', threshold: -30, ratio: 2.5, makeup: 5, enabled: even },
  //zh mix 是效果声占多少，0 是原来的声音，1 是全部处理过的
  //en mix is how much of the effect is heard, 0 is the untouched sound and 1 only the processed one
  { type: 'reverb', id: 'room', decay: 1.1, size: 0.4, mix: room },
]
