/**
 * @neri 1
 * @id neri.cover-ripple
 * @name 封面水波
 * @name:en Cover ripple
 * @version 1.0.0
 * @author NeriPlayer
 * @description 每一次重拍，封面都会荡开一圈水波
 * @description:en Every strong beat sends a ripple across the cover
 * @color #C04FB0
 * @icon M9.3 12a2.7 2.7 0 1 0 5.4 0a2.7 2.7 0 1 0 -5.4 0ZM5.3 12a6.7 6.7 0 1 0 13.4 0a6.7 6.7 0 1 0 -13.4 0ZM6.8 12a5.2 5.2 0 1 0 10.4 0a5.2 5.2 0 1 0 -10.4 0ZM1.4 12a10.6 10.6 0 1 0 21.2 0a10.6 10.6 0 1 0 -21.2 0ZM2.8 12a9.2 9.2 0 1 0 18.4 0a9.2 9.2 0 1 0 -18.4 0Z
 * @permission ui.effect
 * @setting {"key":"strength","type":"slider","title":"幅度","title:en":"Strength","min":0.1,"max":1,"step":0.1,"default":0.5}
 */

const SHADER = `
uniform shader image;
uniform float2 resolution;
uniform float time;
uniform float beat;
uniform float strength;

half4 main(float2 position) {
    float2 center = resolution * 0.5;
    float2 offset = position - center;
    float reach = length(offset) / resolution.x;
    float2 way = offset / max(length(offset), 1.0);
    float wave = sin(reach * 26.0 - time * 5.0);
    float power = strength * (0.10 + beat) * exp(-reach * 2.6) * smoothstep(0.0, 0.08, reach);
    float2 moved = position + way * wave * power * resolution.x * 0.022;
    half4 color = image.eval(clamp(moved, float2(0.0), resolution - 1.0));
    // 波峰上带一点高光，看起来才像水面
    float shine = max(cos(reach * 26.0 - time * 5.0), 0.0) * power * 0.16;
    return half4(min(color.rgb + half(shine) * color.a, half3(color.a)), color.a);
}`

const apply = () => neri.ui.effect('ripple', {
  slot: 'player.cover', shader: SHADER, uniforms: { strength: neri.settings.get('strength') },
})
apply()
neri.settings.onChange(apply)
