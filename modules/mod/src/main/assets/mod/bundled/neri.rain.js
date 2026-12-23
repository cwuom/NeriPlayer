/**
 * @neri 1
 * @id neri.rain
 * @name 细雨
 * @name:en Drizzle
 * @version 1.0.0
 * @author NeriPlayer
 * @description 斜斜的雨丝和落在底部的涟漪
 * @description:en Slanting rain with ripples along the bottom
 * @color #5B6FD6
 * @icon M12 2.2c4 4.9 6.7 8.3 6.7 12a6.7 6.7 0 0 1-13.4 0c0-3.7 2.7-7.1 6.7-12ZM8.1 14.2a3.9 3.9 0 0 0 3.9 3.9v1.6a5.5 5.5 0 0 1-5.5-5.5Z
 * @permission ui.effect
 * @setting {"key":"amount","type":"slider","title":"雨量","title:en":"Amount","min":0.2,"max":1,"step":0.1,"default":0.5}
 * @setting {"key":"wind","type":"slider","title":"风","title:en":"Wind","min":-1,"max":1,"step":0.1,"default":0.3}
 */

const SHADER = `
uniform float2 resolution;
uniform float time;
uniform float dark;
uniform float amount;
uniform float wind;

float hash(float2 p) {
    float3 q = fract(p.xyx * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}

half4 main(float2 position) {
    float unit = min(resolution.x, resolution.y);
    float2 p = position / unit;
    float height = resolution.y / unit;
    float light = 0.0;
    for (int i = 0; i < 3; i++) {
        float layer = float(i);
        float2 g = p;
        g.x += g.y * wind * 0.22;
        g *= float2(24.0 + layer * 16.0, 1.9 + layer * 0.7);
        float column = floor(g.x);
        float seed = hash(float2(column, layer * 3.0));
        g.y += seed * 20.0 - time * (2.6 + seed * 1.2 + layer * 0.4);
        float drop = hash(float2(column, floor(g.y) + layer * 17.0));
        if (drop > amount * 0.52) continue;
        float2 q = fract(g);
        float across = exp(-pow((q.x - 0.5) * (12.0 - layer * 2.0), 2.0));
        // 雨丝上淡下亮，尾端收细
        float along = smoothstep(0.35, 0.95, q.y) * smoothstep(1.0, 0.97, q.y);
        light += across * along * (0.55 - layer * 0.13);
    }
    float floorY = (p.y - height * 0.90) / (height * 0.10);
    if (floorY > 0.0) {
        float2 g = float2(p.x * 5.0, floorY * 2.6);
        float2 cell = floor(g);
        float seed = hash(cell);
        float age = fract(time * (0.45 + 0.3 * seed) + seed);
        float2 q = fract(g) - 0.5 - (float2(hash(cell + 3.0), hash(cell + 5.0)) - 0.5) * 0.4;
        float d = length(q * float2(1.0, 2.1));
        float ring = exp(-pow((d - age * 0.42) * 34.0, 2.0)) * (1.0 - age) * (1.0 - age);
        light += ring * step(seed, amount * 0.9 + 0.2) * 0.9 * smoothstep(0.0, 0.3, floorY);
    }
    float a = clamp(light, 0.0, 0.8);
    float3 tint = mix(float3(0.36, 0.46, 0.60), float3(0.80, 0.88, 1.0), dark);
    return half4(half3(tint * a), half(a));
}`

const apply = () => {
  const { amount, wind } = neri.settings.all()
  neri.ui.effect('rain', { slot: 'player.overlay', shader: SHADER, uniforms: { amount, wind } })
}
apply()
neri.settings.onChange(apply)
