/**
 * @neri 1
 * @id neri.sakura
 * @name 落樱
 * @name:en Falling petals
 * @version 1.0.0
 * @author NeriPlayer
 * @description 花瓣翻转着飘落，也可以换成枫叶色或银杏色
 * @description:en Petals tumble down the player page, also in maple and ginkgo colors
 * @color #EC6A94
 * @icon M12 10.5C7 8.4 7.4 3.2 10.1 1.8L12 3.4L13.9 1.8C16.6 3.2 17 8.4 12 10.5ZM13.43 11.54C13.88 6.13 18.95 4.91 21.11 7.04L20.18 9.34L22.29 10.66C21.79 13.66 16.97 15.64 13.43 11.54ZM12.88 13.21C18.16 11.97 20.89 16.42 19.53 19.14L17.05 18.96L16.46 21.37C13.45 21.82 10.07 17.85 12.88 13.21ZM11.12 13.21C13.93 17.85 10.55 21.82 7.54 21.37L6.95 18.96L4.47 19.14C3.11 16.42 5.84 11.97 11.12 13.21ZM10.57 11.54C7.03 15.64 2.21 13.66 1.71 10.66L3.82 9.34L2.89 7.04C5.05 4.91 10.12 6.13 10.57 11.54Z
 * @permission ui.effect
 * @setting {"key":"amount","type":"slider","title":"数量","title:en":"Amount","min":0.2,"max":1,"step":0.1,"default":0.6}
 * @setting {"key":"color","type":"select","title":"颜色","title:en":"Color","default":"sakura","options":[{"value":"sakura","title":"樱花","title:en":"Sakura"},{"value":"maple","title":"枫红","title:en":"Maple"},{"value":"ginkgo","title":"银杏","title:en":"Ginkgo"}]}
 */

const COLORS = {
  sakura: { tip: '#FFD9E6', base: '#F48FB1' },
  maple: { tip: '#FF9A5A', base: '#C8321E' },
  ginkgo: { tip: '#FFE27A', base: '#D9971A' },
}

const SHADER = `
uniform float2 resolution;
uniform float time;
uniform float amount;
uniform float3 tip;
uniform float3 base;

float hash(float2 p) {
    float3 q = fract(p.xyx * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}

half4 main(float2 position) {
    float unit = min(resolution.x, resolution.y);
    float2 p = position / unit;
    half4 color = half4(0.0);
    for (int i = 0; i < 3; i++) {
        float layer = float(i);
        float scale = 3.2 + layer * 2.3;
        float2 g = p * scale;
        g.x -= time * (0.10 + 0.05 * layer) + sin(time * 0.3 + layer * 2.0) * 0.25;
        float column = floor(g.x);
        g.y += hash(float2(column, layer * 5.0)) * 9.0 - time * (0.34 + 0.08 * layer);
        float2 cell = float2(column, floor(g.y));
        float seed = hash(cell + layer * 23.1);
        if (hash(cell + layer * 9.7 + 3.0) > amount * 0.8) continue;
        float2 q = fract(g) - 0.5 - (float2(hash(cell + 7.1), hash(cell + 13.7)) - 0.5) * 0.34;
        q.x += sin(time * (0.7 + seed) + seed * 6.28) * 0.08;
        float spin = seed * 6.28 + time * (0.4 + seed * 0.6) + sin(time * 0.9 + seed * 9.0) * 0.6;
        q = float2(cos(spin) * q.x - sin(spin) * q.y, sin(spin) * q.x + cos(spin) * q.y);
        // 花瓣在空中翻面：把短边压扁，翻到背面时颜色变淡
        float flip = cos(time * (0.8 + seed * 1.3) + seed * 20.0);
        q /= 0.12 + 0.05 * seed;
        q.y /= max(abs(flip), 0.22);
        float width = 0.62 * sqrt(max(1.0 - q.x * q.x, 0.0)) * (0.78 + 0.30 * q.x);
        float notch = q.x - (0.93 - 0.22 * (1.0 - smoothstep(0.0, 0.26, abs(q.y))));
        float d = max(max(abs(q.y) - width, notch), -0.97 - q.x);
        float soft = 0.05 + 0.10 * layer;
        float a = smoothstep(soft, -soft, d) * (0.92 - 0.24 * layer);
        float vein = 0.10 * exp(-abs(q.y) * 14.0) * (0.5 - 0.5 * q.x);
        float3 tone = mix(base, tip, smoothstep(-0.9, 0.7, q.x)) * (flip > 0.0 ? 1.0 : 0.90) - vein;
        half4 petal = half4(half3(tone * a), half(a));
        color = color + petal * (1.0 - color.a);
    }
    return color;
}`

const apply = () => {
  const { amount, color } = neri.settings.all()
  neri.ui.effect('petals', { slot: 'player.overlay', shader: SHADER, uniforms: { amount, ...COLORS[color] } })
}
apply()
neri.settings.onChange(apply)
