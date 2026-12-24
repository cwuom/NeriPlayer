/**
 * @neri 1
 * @id com.example.aurora-background
 * @name 极光背景
 * @version 1.0.0
 * @author NeriPlayer
 * @description 用自己的画面代替播放页的动态背景，需要 Android 13 或更高版本
 * @permission ui.background
 * @setting {"key":"strength","type":"slider","title":"亮度","min":0.2,"max":1,"step":0.05,"default":0.6}
 */

// 着色器语言是 AGSL，每个像素执行一次 main。
// 应用提供的变量：resolution 画布大小、time 秒数、level 音量、beat 节拍、accent 主题色，用到哪个就声明哪个。
// 循环次数和三角函数越少越流畅；持续掉帧时应用会先降到一半帧率，仍然不行就停用这个背景。

const SHADER = `
uniform float2 resolution;
uniform float time;
uniform float level;
uniform float3 accent;
uniform float strength;

half4 main(float2 position) {
    float2 uv = position / resolution;
    float glow = 0.0;
    for (int i = 0; i < 3; i++) {
        float layer = float(i);
        float wave = sin(uv.x * (3.0 + layer) + time * (0.15 + layer * 0.05) + layer * 1.7) * 0.08;
        float height = 0.3 + layer * 0.13 + wave;
        glow += (0.6 + level * 0.5) * exp(-abs(uv.y - height) * (9.0 - layer * 2.0));
    }
    float3 sky = mix(float3(0.02, 0.03, 0.08), float3(0.05, 0.02, 0.10), uv.y);
    float3 green = mix(float3(0.10, 0.85, 0.55), accent, 0.4 + 0.3 * sin(time * 0.1));
    return half4(half3(sky + green * glow * strength * 0.5), 1.0);
}`

function apply() {
  neri.ui.background({ shader: SHADER, uniforms: { strength: neri.settings.get('strength') } })
}

apply()
neri.settings.onChange(apply)
