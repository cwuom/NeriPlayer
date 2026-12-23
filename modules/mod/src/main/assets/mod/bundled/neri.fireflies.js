/**
 * @neri 1
 * @id neri.fireflies
 * @name 萤火虫
 * @name:en Fireflies
 * @version 1.0.0
 * @author NeriPlayer
 * @description 夜里的点点萤光，在内容后面慢慢游动，跟着节拍变亮
 * @description:en Small lights drift behind the player and brighten with the beat
 * @color #B9A21E
 * @icon M12.16 12.12C7.86 13.08 3.25 9.23 4.44 6.09C7.19 4.18 12.04 7.72 12.16 12.12ZM11.84 12.12C11.96 7.72 16.81 4.18 19.56 6.09C20.75 9.23 16.14 13.08 11.84 12.12ZM12 11.6c2 0 3.2 1.7 3.2 4.6s-1.4 5.6-3.2 5.6-3.2-2.7-3.2-5.6 1.2-4.6 3.2-4.6ZM9.2 15.4h5.6v1.3H9.2Z
 * @permission ui.effect
 * @setting {"key":"glow","type":"slider","title":"亮度","title:en":"Brightness","min":0.3,"max":1,"step":0.1,"default":0.7}
 * @setting {"key":"accented","type":"switch","title":"使用封面的颜色","title:en":"Use the cover color","default":false}
 */

const SHADER = `
uniform float2 resolution;
uniform float time;
uniform float beat;
uniform float3 accent;
uniform float glow;
uniform float accented;

half4 main(float2 position) {
    float unit = min(resolution.x, resolution.y);
    float2 p = position / unit;
    float2 area = resolution / unit;
    float3 light = float3(0.0);
    float3 warm = float3(0.86, 1.0, 0.42);
    for (int i = 0; i < 18; i++) {
        float n = float(i);
        float3 seed = fract(sin(float3(n * 12.99, n * 78.23, n * 37.72) + 1.0) * 43758.55);
        float2 drift = float2(sin(time * (0.10 + 0.10 * seed.x) + seed.y * 6.28), cos(time * (0.08 + 0.09 * seed.y) + seed.z * 6.28));
        float2 center = (0.5 + 0.5 * sin(seed.xy * 6.28 + drift * 1.3 + n)) * area;
        float blink = 0.12 + 0.88 * pow(0.5 + 0.5 * sin(time * (0.4 + 0.7 * seed.z) + seed.x * 40.0), 2.0);
        float2 q = p - center;
        float d = dot(q, q);
        float size = 0.00003 + 0.00016 * seed.z * seed.z;
        light += mix(warm, float3(1.0, 0.86, 0.40), seed.x) * blink * (size / (d + size * 0.35) - size / (0.030 + size)) * step(d, 0.030);
    }
    light *= glow * (0.75 + 0.6 * beat);
    float3 tone = mix(light, dot(light, float3(0.40)) * accent * 1.6, accented);
    float a = clamp(max(tone.r, max(tone.g, tone.b)), 0.0, 1.0);
    return half4(half3(min(tone, float3(a))), half(a));
}`

const apply = () => {
  const { glow, accented } = neri.settings.all()
  neri.ui.effect('fireflies', { slot: 'player.backdrop', shader: SHADER, uniforms: { glow, accented } })
}
apply()
neri.settings.onChange(apply)
