/**
 * @neri 1
 * @id com.example.snow-effect
 * @name 飘雪
 * @version 1.0.0
 * @author NeriPlayer
 * @description 在播放页上飘落雪花，需要 Android 13 或更高版本
 * @permission ui.effect
 * @setting {"key":"amount","type":"slider","title":"雪量","min":0.1,"max":1,"step":0.1,"default":0.5}
 * @setting {"key":"alpha","type":"slider","title":"不透明度","min":0.2,"max":1,"step":0.1,"default":0.7}
 */

// player.overlay 盖在播放页最上层，不会挡住点击。没有画东西的地方必须返回透明，
// AGSL 要求颜色先乘上透明度，所以这里返回 half4(a, a, a, a)。

const SHADER = `
uniform float2 resolution;
uniform float time;
uniform float amount;

float random(float2 cell) {
    return fract(sin(dot(cell, float2(12.9898, 78.233))) * 43758.5453);
}

half4 main(float2 position) {
    float2 uv = position / resolution.x;
    float snow = 0.0;
    for (int i = 0; i < 3; i++) {
        float layer = float(i);
        float scale = 7.0 + layer * 5.0;
        float2 grid = uv * scale;
        grid.y -= time * (1.0 - layer * 0.2);
        grid.x += sin(time * 0.4 + layer * 2.0) * 0.4;
        float2 cell = floor(grid);
        float2 offset = float2(random(cell), random(cell + 17.0)) * 0.6 + 0.2;
        float visible = step(1.0 - amount * 0.6, random(cell + 41.0));
        float radius = 0.05 + 0.05 * random(cell + 7.0);
        snow += visible * (1.0 - smoothstep(radius * 0.4, radius, distance(fract(grid), offset))) * (1.0 - layer * 0.25);
    }
    float a = clamp(snow, 0.0, 1.0);
    return half4(a, a, a, a);
}`

function apply() {
  neri.ui.effect('snow', {
    slot: 'player.overlay',
    shader: SHADER,
    uniforms: { amount: neri.settings.get('amount') },
    alpha: neri.settings.get('alpha'),
  })
}

apply()
neri.settings.onChange(apply)
