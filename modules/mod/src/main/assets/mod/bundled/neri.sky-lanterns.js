/**
 * @neri 1
 * @id neri.sky-lanterns
 * @name 孔明灯
 * @name:en Sky lanterns
 * @version 1.0.0
 * @author NeriPlayer
 * @description 孔明灯从播放页背景里慢慢升起
 * @description:en Paper lanterns drift upwards behind the player page
 * @color #D9951F
 * @icon M7.2 2.6h9.6c1.6 0 2.8 1.4 2.5 3l-1.7 10.3a2 2 0 0 1-2 1.7H8.4a2 2 0 0 1-2-1.7L4.7 5.6c-.3-1.6.9-3 2.5-3ZM8.2 19.4h7.6v1.9H8.2ZM12 7.6c2 2.2 2.9 3.6 2.9 5a2.9 2.9 0 0 1-5.8 0c0-1.4.9-2.8 2.9-5Z
 * @permission ui.effect
 * @setting {"key":"amount","type":"slider","title":"数量","title:en":"Amount","min":0.2,"max":1,"step":0.1,"default":0.5}
 */

// 所有长度都以画布的短边为 1，手机、平板和横屏看到的大小一致。
const SHADER = `
uniform float2 resolution;
uniform float time;
uniform float beat;
uniform float amount;

float hash(float2 p) {
    float3 q = fract(p.xyx * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}
float2 turn(float2 p, float a) {
    float c = cos(a);
    float s = sin(a);
    return float2(c * p.x - s * p.y, s * p.x + c * p.y);
}
half4 paint(float3 color, float a) { return half4(half3(color * a), half(a)); }
half4 over(half4 top, half4 bottom) { return top + bottom * (1.0 - top.a); }
float inside(float d, float pixel) { return smoothstep(pixel, -pixel, d); }
half4 glow(float3 light) {
    float a = clamp(max(light.r, max(light.g, light.b)), 0.0, 1.0);
    return half4(half3(min(light, float3(a))), half(a));
}
half4 main(float2 position) {
    float unit = min(resolution.x, resolution.y);
    float2 p = position / unit;
    half4 color = half4(0.0);
    for (int i = 0; i < 3; i++) {
        float layer = float(i);
        float scale = 2.3 + layer * 2.1;
        float2 g = p * scale;
        g.x += sin(time * 0.12 + layer * 2.0) * 0.22;
        float column = floor(g.x);
        g.y += hash(float2(column, layer * 5.0)) * 9.0 + time * (0.15 + 0.05 * layer);
        float2 cell = float2(column, floor(g.y));
        float seed = hash(cell + layer * 23.1);
        if (hash(cell + 3.0 + layer) > amount * 0.78) continue;
        float2 q = fract(g) - 0.5 - (float2(hash(cell + 7.1), hash(cell + 13.7)) - 0.5) * 0.36;
        q = turn(q, sin(time * 0.6 + seed * 6.28) * 0.10);
        float size = 0.105 + 0.035 * seed;
        float2 e = q / size;
        float flicker = 0.86 + 0.14 * sin(time * (3.0 + seed * 3.0) + seed * 20.0) + beat * 0.12;
        // 上宽下窄，顶部收圆
        float width = 0.72 + 0.20 * smoothstep(1.0, -0.7, e.y);
        float top = -1.0 + 0.55 * pow(abs(e.x) / 0.92, 3.0);
        float d = max(abs(e.x) - width, max(top - e.y, e.y - 1.0)) * size;
        float soft = 0.004 + 0.007 * layer;
        float heart = exp(-dot(e - float2(0.0, 0.85), e - float2(0.0, 0.85)) * 0.95);
        float3 paper = mix(float3(0.80, 0.26, 0.08), float3(1.0, 0.86, 0.50), heart) * flicker;
        paper *= 1.0 - 0.12 * smoothstep(0.06, 0.0, abs(abs(e.x) - 0.40));
        float far = 1.0 - 0.24 * layer;
        half4 lamp = paint(paper, inside(d, soft) * 0.94 * far);
        float2 bloom = e - float2(0.0, 0.35);
        lamp = over(lamp, glow(float3(1.0, 0.50, 0.18) * exp(-dot(bloom, bloom) * 0.42) * 0.36 * flicker * far));
        color = over(color, lamp);
    }
    return color;
}
`

const apply = () => neri.ui.effect('lanterns', {
  // 画在背景之上、封面和按钮之下，不会挡住内容
  slot: 'player.backdrop',
  shader: SHADER,
  uniforms: { amount: neri.settings.get('amount') },
})
apply()
neri.settings.onChange(apply)
