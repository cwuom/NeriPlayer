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
 * @setting {"key":"alpha","type":"slider","title":"不透明度","title:en":"Opacity","min":0.1,"max":1,"step":0.1,"default":0.5}
 * @result 播放页底部多一排随声音起伏的细柱
 * @result:en A row of thin bars at the bottom of the player that move with the sound
 * @needs Android 13 或更新的手机
 * @needs:en A phone with Android 13 or later
 */

//zh 声明 uniform shader spectrum 以后，应用会把正在播放的声音准备好，不用运行脚本。
//en Once uniform shader spectrum is declared the app prepares the playing sound. The script does not have to run.
//zh 频谱有 64 个点，从左到右是低音到高音：.r 是现在有多响，.g 是最近的最高点，都是 0 到 1。
//en The spectrum has 64 points from bass on the left to treble on the right: .r is how loud it is now, .g the recent peak, both 0 to 1.
const SHADER = `
uniform float2 resolution;
uniform half4 accent;
uniform shader spectrum;

const float BARS = 32.0;

half4 main(float2 position) {
    float cell = resolution.x / BARS;
    float column = floor(position.x / cell) + 0.5;
    float heard = spectrum.eval(float2(column / BARS * 64.0, 0.5)).r;
    // TODO: {{换成你的样子，0.2 是最高的柱子占多少，0.25 是柱子的粗细|make it your own, 0.2 is how high the tallest bar gets, 0.25 how thick the bars are}}
    float top = heard * 0.2 * resolution.y;
    float up = resolution.y - position.y;
    float away = length(float2(position.x - column * cell, max(up - top, 0.0)));
    float a = clamp(cell * 0.25 - away + 0.5, 0.0, 1.0);
    return half4(accent.rgb, 1.0) * half(a);
}`

function apply() {
  neri.ui.effect('spectrum', { slot: 'player.backdrop', shader: SHADER, alpha: neri.settings.get('alpha') })
}

apply()
neri.settings.onChange(apply)
