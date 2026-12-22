/**
 * @neri 1
 * @id neri.starfield
 * @name 星空
 * @name:en Starry sky
 * @version 1.0.0
 * @author NeriPlayer
 * @description 缓缓移动的星空和偶尔划过的流星，代替播放页的动态背景
 * @description:en A slowly turning sky with the occasional meteor, in place of the moving background
 * @color #7C5CE0
 * @icon M20.6 14.900A9 9 0 1 1 9.100 3.400a7.200 7.200 0 0 0 11.500 11.500ZM16.1 5.4a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0ZM12.95 9.2a0.95 0.95 0 1 0 1.9 0a0.95 0.95 0 1 0 -1.9 0ZM19.9 10a0.8 0.8 0 1 0 1.6 0a0.8 0.8 0 1 0 -1.6 0Z
 * @permission ui.background
 * @setting {"key":"meteors","type":"switch","title":"流星","title:en":"Meteors","default":true}
 * @setting {"key":"accented","type":"slider","title":"融入封面颜色","title:en":"Blend in the cover color","min":0,"max":1,"step":0.1,"default":0.5}
 */

const SHADER = `
uniform float2 resolution;
uniform float time;
uniform float beat;
uniform float3 accent;
uniform float meteors;
uniform float accented;

float hash(float2 p) {
    float3 q = fract(p.xyx * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}

float noise(float2 p) {
    float2 i = floor(p);
    float2 f = p - i;
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + float2(1.0, 0.0)), f.x), mix(hash(i + float2(0.0, 1.0)), hash(i + 1.0), f.x), f.y);
}

half4 main(float2 position) {
    float unit = min(resolution.x, resolution.y);
    float2 p = position / unit;
    float2 area = resolution / unit;
    float2 v = p / area;
    float cloud = noise(p * 1.7 + time * 0.010) * 0.62 + noise(p * 4.1 - time * 0.014) * 0.38;
    float band = exp(-pow((p.x * 0.75 + p.y * 0.42 - 0.95) * 1.7, 2.0));
    float3 nebula = mix(float3(0.22, 0.24, 0.55), accent, accented);
    float3 color = mix(float3(0.016, 0.020, 0.050), float3(0.034, 0.030, 0.076), v.y);
    color += nebula * band * cloud * cloud * 0.55;
    for (int i = 0; i < 3; i++) {
        float layer = float(i);
        float2 g = p * (9.0 + layer * 9.0) + float2(time * (0.020 - 0.005 * layer), layer * 17.0);
        float2 cell = floor(g);
        float seed = hash(cell);
        float2 q = fract(g) - 0.5 - (float2(hash(cell + 3.0), hash(cell + 5.0)) - 0.5) * 0.7;
        float twinkle = 0.62 + 0.38 * sin(time * (0.7 + seed * 1.6) + seed * 40.0);
        float shine = step(0.42, seed) * pow(seed, 7.0) * twinkle * (1.0 + beat * 0.5);
        float d = dot(q, q);
        float3 tint = mix(float3(0.72, 0.82, 1.0), float3(1.0, 0.88, 0.74), hash(cell + 8.0));
        color += tint * shine * (exp(-d * 900.0) + 0.10 * exp(-d * 70.0));
    }
    if (meteors > 0.5) {
        float round = floor(time / 6.5);
        float age = fract(time / 6.5) * 6.5;
        float2 start = float2(0.35 + 0.75 * hash(float2(round, 1.0)), 0.04 + 0.34 * hash(float2(round, 2.0))) * area;
        float2 way = normalize(float2(-1.0, 0.55 + 0.25 * hash(float2(round, 3.0))));
        float2 q = p - start - way * age * 0.85;
        float back = dot(q, -way);
        float side = abs(dot(q, float2(-way.y, way.x)));
        float fade = smoothstep(0.0, 0.15, age) * smoothstep(1.25, 0.5, age);
        color += float3(0.86, 0.93, 1.0) * step(0.0, back) * exp(-back * 7.0) * exp(-side * 620.0) * fade;
    }
    color += (hash(position) - 0.5) / 255.0;
    return half4(half3(color), 1.0);
}`

const apply = () => {
  const { meteors, accented } = neri.settings.all()
  neri.ui.background({ shader: SHADER, uniforms: { meteors, accented } })
}
apply()
neri.settings.onChange(apply)
