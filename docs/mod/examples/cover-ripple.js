/**
 * @neri 1
 * @id com.example.cover-ripple
 * @name 封面水波
 * @version 1.0.0
 * @author NeriPlayer
 * @description 封面随节拍荡开一圈水波，需要 Android 13 或更高版本
 * @permission ui.effect
 * @setting {"key":"strength","type":"slider","title":"幅度","min":0,"max":1,"step":0.1,"default":0.4}
 */

// player.cover 作用在封面图上：声明 uniform shader image，用 image.eval(坐标) 取封面的像素。
// 移动坐标就能让画面变形，不需要自己画封面。

const SHADER = `
uniform shader image;
uniform float2 resolution;
uniform float time;
uniform float beat;
uniform float strength;

half4 main(float2 position) {
    float2 center = resolution * 0.5;
    float2 offset = position - center;
    float distance = length(offset) / resolution.x;
    float wave = sin(distance * 30.0 - time * 6.0) * exp(-distance * 3.0);
    float2 direction = offset / max(length(offset), 1.0);
    float2 moved = position + direction * wave * strength * (0.2 + beat) * resolution.x * 0.02;
    return image.eval(clamp(moved, float2(0.0), resolution - 1.0));
}`

function apply() {
  neri.ui.effect('ripple', {
    slot: 'player.cover', shader: SHADER, uniforms: { strength: neri.settings.get('strength') },
  })
}

apply()
neri.settings.onChange(apply)
