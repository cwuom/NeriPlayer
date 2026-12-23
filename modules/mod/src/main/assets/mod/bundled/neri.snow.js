/**
 * @neri 1
 * @id neri.snow
 * @name 飘雪
 * @name:en Snowfall
 * @version 1.0.0
 * @author NeriPlayer
 * @description 远处是细雪，近处能看清雪花的六个角
 * @description:en Fine snow far away, six-armed crystals up close
 * @color #4FA3D9
 * @icon M12.72 10.4L12.72 7.4L15.06 6.05L14.38 4.88L12.72 5.84L12.72 1.8L11.28 1.8L11.28 5.84L9.62 4.88L8.94 6.05L11.28 7.4L11.28 10.4ZM13.75 11.82L16.34 10.32L18.68 11.67L19.36 10.5L17.69 9.54L21.19 7.52L20.47 6.28L16.97 8.3L16.97 6.38L15.62 6.38L15.62 9.08L13.03 10.58ZM13.03 13.42L15.62 14.92L15.62 17.62L16.97 17.62L16.97 15.7L20.47 17.72L21.19 16.48L17.69 14.46L19.36 13.5L18.68 12.33L16.34 13.68L13.75 12.18ZM11.28 13.6L11.28 16.6L8.94 17.95L9.62 19.12L11.28 18.16L11.28 22.2L12.72 22.2L12.72 18.16L14.38 19.12L15.06 17.95L12.72 16.6L12.72 13.6ZM10.25 12.18L7.66 13.68L5.32 12.33L4.64 13.5L6.31 14.46L2.81 16.48L3.53 17.72L7.03 15.7L7.03 17.62L8.38 17.62L8.38 14.92L10.97 13.42ZM10.97 10.58L8.38 9.08L8.38 6.38L7.03 6.38L7.03 8.3L3.53 6.28L2.81 7.52L6.31 9.54L4.64 10.5L5.32 11.67L7.66 10.32L10.25 11.82Z
 * @permission ui.effect
 * @setting {"key":"amount","type":"slider","title":"雪量","title:en":"Amount","min":0.2,"max":1,"step":0.1,"default":0.6}
 * @setting {"key":"alpha","type":"slider","title":"不透明度","title:en":"Opacity","min":0.2,"max":1,"step":0.1,"default":0.8}
 * @setting {"key":"crystals","type":"switch","title":"近处的雪花晶体","title:en":"Crystals up close","default":true}
 */

const SHADER = `
uniform float2 resolution;
uniform float time;
uniform float dark;
uniform float amount;
uniform float crystals;

float hash(float2 p) {
    float3 q = fract(p.xyx * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}

float line(float2 p, float2 a, float2 b) {
    float2 e = b - a;
    return length(p - a - e * clamp(dot(p - a, e) / dot(e, e), 0.0, 1.0));
}

// 六个角完全一样，折叠到一个角里只画一次
float crystal(float2 p, float radius) {
    float sector = 1.0471976;
    float angle = mod(atan(p.y, p.x) + sector * 0.5, sector) - sector * 0.5;
    float2 q = length(p) * float2(cos(angle), abs(sin(angle))) / radius;
    float d = line(q, float2(0.0), float2(1.0, 0.0));
    d = min(d, line(q, float2(0.42, 0.0), float2(0.60, 0.28)));
    d = min(d, line(q, float2(0.70, 0.0), float2(0.82, 0.19)));
    return d * radius;
}

half4 main(float2 position) {
    float unit = min(resolution.x, resolution.y);
    float2 p = position / unit;
    float snow = 0.0;
    for (int i = 0; i < 4; i++) {
        float layer = float(i);
        float scale = 3.4 + layer * layer * 1.9 + layer * 1.6;
        float2 g = p * scale;
        g.x += sin(time * 0.25 + layer * 1.9) * 0.35 + sin(p.y * 2.0 + time * 0.4 + layer) * 0.18;
        float column = floor(g.x);
        g.y += hash(float2(column, layer * 7.0)) * 9.0 - time * (0.42 + 0.10 * layer);
        float2 cell = float2(column, floor(g.y));
        float seed = hash(cell + layer * 31.7);
        if (hash(cell + layer * 11.3 + 5.0) > amount * (i == 0 ? 0.5 : 0.85)) continue;
        float2 q = fract(g) - 0.5 - (float2(hash(cell + 7.1), hash(cell + 13.7)) - 0.5) * 0.4;
        q.x += sin(time * (0.5 + seed) + seed * 6.28) * 0.07;
        if (i == 0 && crystals > 0.5) {
            float spin = time * (seed - 0.5) * 0.7 + seed * 6.28;
            q = float2(cos(spin) * q.x - sin(spin) * q.y, sin(spin) * q.x + cos(spin) * q.y);
            float radius = 0.075 + 0.05 * seed;
            float d = crystal(q, radius);
            float pixel = scale / unit;
            snow += smoothstep(0.0075 + pixel, 0.0075 - pixel, d) * 0.62 + 0.13 * exp(-dot(q, q) * 160.0);
        } else {
            float radius = (i == 0 ? 0.05 : 0.10) + 0.07 * seed;
            float d = length(q) / radius;
            snow += exp(-d * d * 2.6) * (0.9 - layer * 0.13) * (0.55 + 0.45 * seed);
        }
    }
    float a = clamp(snow, 0.0, 1.0);
    float3 tint = mix(float3(0.45, 0.58, 0.78), float3(0.95, 0.98, 1.0), dark);
    return half4(half3(tint * a), half(a));
}`

const apply = () => {
  const { amount, alpha, crystals } = neri.settings.all()
  neri.ui.effect('snow', { slot: 'player.overlay', shader: SHADER, uniforms: { amount, crystals }, alpha })
}
apply()
neri.settings.onChange(apply)
