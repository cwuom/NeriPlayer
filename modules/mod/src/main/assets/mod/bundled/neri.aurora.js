/**
 * @neri 1
 * @id neri.aurora
 * @name 极光
 * @name:en Aurora
 * @version 1.0.0
 * @author NeriPlayer
 * @description 用一片会随音乐起伏的极光代替播放页的动态背景
 * @description:en Replaces the moving background with an aurora that follows the music
 * @color #1FA88A
 * @icon M2.6 17.8V9.6C5.4 5.4 8 6.2 10.6 7.8S16 9.8 21.4 4.200V8.200C16.6 13.800 13 13.400 10.200 12S5.400 11.600 2.600 17.800ZM5.200 20.400V16.600C6.900 14.500 8.500 14.700 10.200 15.500S15.500 17 19.200 13V16.200C15.800 19.900 12.600 19.700 10.200 18.600S6.900 17.700 5.200 20.400Z
 * @permission ui.background
 * @setting {"key":"strength","type":"slider","title":"亮度","title:en":"Brightness","min":0.3,"max":1,"step":0.05,"default":0.7}
 * @setting {"key":"accented","type":"slider","title":"融入封面颜色","title:en":"Blend in the cover color","min":0,"max":1,"step":0.1,"default":0.4}
 */

const SHADER = `
uniform float2 resolution;
uniform float time;
uniform float level;
uniform float3 accent;
uniform float strength;
uniform float accented;

float hash(float2 p) {
    float3 q = fract(p.xyx * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}

float noise(float x) {
    float i = floor(x);
    float f = x - i;
    return mix(hash(float2(i, 3.0)), hash(float2(i + 1.0, 3.0)), f * f * (3.0 - 2.0 * f));
}

half4 main(float2 position) {
    float2 uv = position / resolution;
    float unit = min(resolution.x, resolution.y);
    float x = position.x / unit;
    float3 sky = mix(float3(0.014, 0.024, 0.066), float3(0.026, 0.078, 0.098), uv.y * uv.y);
    float3 light = float3(0.0);
    for (int i = 0; i < 3; i++) {
        float layer = float(i);
        float flow = time * (0.05 + 0.02 * layer);
        float bend = noise(x * 1.3 + flow + layer * 9.0) - 0.5;
        float edge = 0.36 + layer * 0.12 + bend * 0.26 + sin(x * 2.1 - flow * 2.0 + layer) * 0.035;
        // 光幕下沿清楚，向上拉出一缕缕渐隐的光
        float rays = 0.55 + 0.45 * noise(x * 13.0 + bend * 7.0 + flow * 5.0 + layer * 20.0);
        float up = edge - uv.y;
        float curtain = smoothstep(-0.055, 0.012, up) * exp(-max(up, 0.0) * (5.2 - layer));
        float3 low = float3(0.16, 0.95, 0.58);
        float3 high = float3(0.42, 0.30, 0.98);
        float3 tone = mix(low, high, clamp(up * 3.4, 0.0, 1.0));
        light += mix(tone, accent, accented * 0.7) * curtain * rays * (0.66 - 0.20 * layer);
    }
    float2 cell = floor(position / unit * 70.0);
    float star = step(0.992, hash(cell)) * (0.6 + 0.4 * sin(time + hash(cell + 9.0) * 6.28)) * (1.0 - uv.y);
    float2 inside = fract(position / unit * 70.0) - 0.5;
    sky += star * exp(-dot(inside, inside) * 40.0) * 0.8;
    // 天光落在下方，下半页不至于一片漆黑
    sky += mix(float3(0.05, 0.22, 0.16), accent * 0.20, accented) * exp(-abs(uv.y - 0.74) * 5.0) * (0.35 + 0.25 * level);
    float3 color = sky + light * strength * (0.75 + 0.5 * level);
    // 少量抖动，深色渐变上不会出现一圈圈色带
    color += (hash(position) - 0.5) / 255.0;
    return half4(half3(color), 1.0);
}`

const apply = () => {
  const { strength, accented } = neri.settings.all()
  neri.ui.background({ shader: SHADER, uniforms: { strength, accented } })
}
apply()
neri.settings.onChange(apply)
