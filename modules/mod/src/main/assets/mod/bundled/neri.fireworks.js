/**
 * @neri 1
 * @id neri.fireworks
 * @name 烟花
 * @name:en Fireworks
 * @version 1.0.0
 * @author NeriPlayer
 * @description 播放页背景里不时升起一朵烟花
 * @description:en Fireworks burst behind the player page now and then
 * @color #E07A2C
 * @icon M11.15 9.2L11.32 2.4C11.32 1.38 12.68 1.38 12.68 2.4L12.85 9.2C12.85 10.22 11.15 10.22 11.15 9.2ZM13.94 8.85L16.19 6.85C16.91 6.13 17.87 7.09 17.15 7.81L15.15 10.06C14.43 10.78 13.22 9.57 13.94 8.85ZM14.8 11.15L21.6 11.32C22.62 11.32 22.62 12.68 21.6 12.68L14.8 12.85C13.78 12.85 13.78 11.15 14.8 11.15ZM15.15 13.94L17.15 16.19C17.87 16.91 16.91 17.87 16.19 17.15L13.94 15.15C13.22 14.43 14.43 13.22 15.15 13.94ZM12.85 14.8L12.68 21.6C12.68 22.62 11.32 22.62 11.32 21.6L11.15 14.8C11.15 13.78 12.85 13.78 12.85 14.8ZM10.06 15.15L7.81 17.15C7.09 17.87 6.13 16.91 6.85 16.19L8.85 13.94C9.57 13.22 10.78 14.43 10.06 15.15ZM9.2 12.85L2.4 12.68C1.38 12.68 1.38 11.32 2.4 11.32L9.2 11.15C10.22 11.15 10.22 12.85 9.2 12.85ZM8.85 10.06L6.85 7.81C6.13 7.09 7.09 6.13 7.81 6.85L10.06 8.85C10.78 9.57 9.57 10.78 8.85 10.06ZM17.83 5.07a1.1 1.1 0 1 0 2.2 0a1.1 1.1 0 1 0 -2.2 0ZM17.83 18.93a1.1 1.1 0 1 0 2.2 0a1.1 1.1 0 1 0 -2.2 0ZM3.97 18.93a1.1 1.1 0 1 0 2.2 0a1.1 1.1 0 1 0 -2.2 0ZM3.97 5.07a1.1 1.1 0 1 0 2.2 0a1.1 1.1 0 1 0 -2.2 0Z
 * @permission ui.effect
 * @setting {"key":"amount","type":"slider","title":"数量","title:en":"Amount","min":0.2,"max":1,"step":0.1,"default":0.6}
 */

// 所有长度都以画布的短边为 1，手机、平板和横屏看到的大小一致。
const SHADER = `
uniform float2 resolution;
uniform float time;
uniform float amount;

float hash(float2 p) {
    float3 q = fract(p.xyx * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}
half4 glow(float3 light) {
    float a = clamp(max(light.r, max(light.g, light.b)), 0.0, 1.0);
    return half4(half3(min(light, float3(a))), half(a));
}
half4 main(float2 position) {
    float unit = min(resolution.x, resolution.y);
    float2 p = position / unit;
    float2 area = resolution / unit;
    float3 light = float3(0.0);
    for (int i = 0; i < 5; i++) {
        float n = float(i);
        if (n > amount * 5.0) continue;
        float clock = time * 0.27 + n * 0.217;
        float round = floor(clock);
        float age = fract(clock) * 3.7;
        float2 seed = float2(hash(float2(round, n)), hash(float2(n + 9.0, round)));
        float2 center = float2(0.10 + 0.80 * seed.x, 0.08 + 0.50 * seed.y) * area;
        float hue = hash(float2(round + 4.0, n * 3.0));
        float3 tone = hue < 0.34 ? float3(1.0, 0.72, 0.30) : (hue < 0.67 ? float3(1.0, 0.34, 0.36) : float3(0.45, 0.72, 1.0));
        float2 q = p - center;
        if (age < 0.7) {
            float rise = age / 0.7;
            float head = (1.0 - rise) * (1.0 - rise) * (area.y - center.y);
            float back = q.y - head;
            light += float3(1.0, 0.86, 0.62) * step(0.0, back) * exp(-back * 16.0) * exp(-abs(q.x + sin(back * 30.0) * 0.002) * 420.0) * 0.8;
            continue;
        }
        float t = age - 0.7;
        float reach = 0.27 * (0.75 + 0.5 * seed.y) * (1.0 - exp(-2.6 * t));
        float fade = exp(-t * 1.15) * smoothstep(3.0, 1.8, t);
        q.y -= 0.045 * t * t;
        float distance = length(q);
        if (distance > reach * 1.25 + 0.08) continue;
        float angle = atan(q.y, q.x) + seed.x * 6.28;
        for (int ring = 0; ring < 2; ring++) {
            float r = float(ring);
            float arms = 26.0 - r * 10.0;
            float sector = angle / 6.2831853 * arms;
            float index = floor(sector);
            float spark = hash(float2(index, round + n * 5.0 + r * 40.0));
            float radius = reach * (1.0 - r * 0.42) * (0.66 + 0.38 * spark);
            float across = (fract(sector) - 0.5) / arms * 6.2831853 * distance;
            float along = distance - radius;
            float trail = along < 0.0 ? exp(along * (24.0 + 26.0 * t)) : exp(-along * 420.0);
            float twinkle = t > 0.9 ? 0.45 + 0.55 * sin(time * 26.0 + spark * 50.0) : 1.0;
            float shine = trail * exp(-abs(across) * (260.0 + 120.0 * r));
            light += mix(tone, float3(1.0, 0.97, 0.90), exp(-t * 3.2)) * shine * fade * twinkle * 1.5;
        }
        light += tone * exp(-distance * distance * 60.0) * exp(-t * 6.0) * 0.7;
    }
    return glow(light);
}
`

const apply = () => neri.ui.effect('fireworks', {
  // 画在背景之上、封面和按钮之下，不会挡住内容
  slot: 'player.backdrop',
  shader: SHADER,
  uniforms: { amount: neri.settings.get('amount') },
})
apply()
neri.settings.onChange(apply)
