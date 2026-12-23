/**
 * @neri 1
 * @id com.example.spectrum-bars
 * @name 频谱
 * @version 1.0.0
 * @author NeriPlayer
 * @description 播放页底部随声音起伏的细柱，需要 Android 13 或更高版本
 * @permission ui.effect
 * @setting {"key":"height","type":"slider","title":"高度","min":0.1,"max":0.4,"step":0.05,"default":0.2}
 * @setting {"key":"alpha","type":"slider","title":"不透明度","min":0.1,"max":1,"step":0.1,"default":0.5}
 */

// 声明 uniform shader spectrum 以后，应用会把正在播放的声音准备好，着色器直接读。
// 全程不需要运行脚本，也不需要 audio.read 权限。
//
// 频谱有 64 个点，横着排成一条：.r 是这一段现在有多响，.g 是最近的最高点，都是 0 到 1。

const SHADER = `
uniform float2 resolution;
uniform half4 accent;
uniform float height;
uniform shader spectrum;

const float BARS = 40.0;

half4 main(float2 position) {
    float up = resolution.y - position.y;
    float tallest = resolution.y * height;
    float cell = resolution.x / BARS;
    float radius = cell * 0.22;
    // 柱子上面什么都没有，先返回，省下后面的计算
    if (up > tallest + cell) return half4(0.0);

    float column = floor(position.x / cell);
    half2 heard = spectrum.eval(float2((column + 0.5) / BARS * 64.0, 0.5)).rg;
    float across = abs(position.x - (column + 0.5) * cell);

    // 到柱子中线的距离减去半径，小于 0 就在柱子里面，边缘用一个点的宽度过渡
    float top = float(heard.r) * tallest;
    float bar = clamp(radius - length(float2(across, max(up - top, 0.0))) + 0.5, 0.0, 1.0);
    // 越往下越淡，不抢按钮和文字
    bar *= 0.25 + 0.75 * up / tallest;

    // 最高点留一个小圆点，慢慢落下
    float mark = float(heard.g) * tallest + radius * 3.0;
    float tip = clamp(radius - length(float2(across, up - mark)) + 0.5, 0.0, 1.0) * step(0.02, float(heard.g)) * 0.7;

    half a = half(max(bar, tip));
    return half4(mix(half3(1.0), accent.rgb, 0.6), 1.0) * a;
}`

function apply() {
  neri.ui.effect('bars', {
    slot: 'player.backdrop',
    shader: SHADER,
    uniforms: { height: neri.settings.get('height') },
    alpha: neri.settings.get('alpha'),
  })
}

apply()
neri.settings.onChange(apply)
