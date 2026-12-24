/// 流体背景的着色器，逐行对应安卓的 hyper_background_effect.glsl。运行时编译，系统会缓存结果
nonisolated enum FluidShader {
    static let source = """
    #include <metal_stdlib>
    using namespace metal;

    struct Fluid {
        float4 points[5];
        float4 colors[5];
        float4 bound;
        float4 backdrop;
        float2 resolution;
        float2 drift;
        float time;
        float saturation;
        float light;
        float beat;
        float motion;
        float zoom;
        float pulse;
        float strength;
    };

    vertex float4 fluidVertex(uint index [[vertex_id]]) {
        return float4(index == 1 ? 3 : -1, index == 2 ? 3 : -1, 0, 1);
    }

    static float3 toHsv(float3 c) {
        float4 K = float4(0.0, -1.0 / 3.0, 2.0 / 3.0, -1.0);
        float4 p = mix(float4(c.bg, K.wz), float4(c.gb, K.xy), step(c.b, c.g));
        float4 q = mix(float4(p.xyw, c.r), float4(c.r, p.yzx), step(p.x, c.r));
        float d = q.x - min(q.w, q.y);
        float e = 1.0e-10;
        return float3(abs(q.z + (q.w - q.y) / (6.0 * d + e)), d / (q.x + e), q.x);
    }

    static float3 toRgb(float3 c) {
        float4 K = float4(1.0, 2.0 / 3.0, 1.0 / 3.0, 3.0);
        float3 p = abs(fract(c.xxx + K.xyz) * 6.0 - K.www);
        return c.z * mix(K.xxx, saturate(p - K.xxx), c.y);
    }

    // 垫在下面的一层：封面的暗色，上方有一团柔光，底部压暗
    static float3 calm(float3 color, float2 at, float2 size) {
        float glow = 1.0 - saturate(distance(at, size * float2(0.5, 0.24)) / (max(size.x, size.y) * 0.62));
        float3 result = mix(color, mix(color, float3(1.0), 0.14), glow);
        float y = at.y / size.y;
        result *= 1.0 - 0.28 * saturate((y - 0.55) / 0.45);
        return result * (1.0 - 0.12 * (1.0 - y));
    }

    fragment float4 fluidFragment(float4 position [[position]], constant Fluid &fluid [[buffer(0)]]) {
        constexpr float turn = 6.2832;
        float2 whole = position.xy / fluid.resolution;
        whole.y = 1.0 - whole.y;
        float2 uv = (whole - 0.5) / fluid.zoom + 0.5;

        if (fluid.beat > 0.0) {
            float wave = sin((whole.y + fluid.time * 0.12) * turn) * cos((whole.x - fluid.time * 0.10) * turn);
            float ring = sin((distance(whole, float2(0.5)) * 5.5 - fluid.time * 0.18) * turn);
            uv += fluid.beat * 0.0110 * float2(wave, -wave);
            uv += fluid.beat * 0.0085 * normalize(whole - 0.5 + 1e-4) * ring;
        }
        if (fluid.motion > 0.0) {
            float ribbon = sin(((whole.x * 1.7 + whole.y * 2.3) - fluid.time * 0.12) * turn);
            uv += fluid.motion * 0.0062 * float2(ribbon, -ribbon * 0.75);
        }
        uv += fluid.drift;
        uv = (uv - fluid.bound.xy) / fluid.bound.zw;

        float3 sum = float3(0.0);
        float total = 0.0;
        for (int i = 0; i < 5; i++) {
            float2 away = uv - fluid.points[i].xy;
            float radius = fluid.points[i].z;
            float weight = 1.0 / (1.0 + dot(away, away) / max(radius * radius, 1e-4) * 9.3);
            weight *= weight;
            sum += fluid.colors[i].rgb * weight;
            total += weight;
        }

        float pulse = fluid.pulse;
        float3 hsv = toHsv(sum / max(total, 1e-5));
        float boosted = hsv.y * (1.16 + 0.06 * pulse) + 0.030 * pulse * fluid.saturation;
        hsv.y = saturate(min(boosted, mix(0.66, 0.82, smoothstep(0.34, 0.74, hsv.z))));
        hsv.z = saturate((hsv.z - 0.5) * (1.26 + 0.06 * pulse) + 0.5 + 0.018 * pulse);
        float3 color = toRgb(hsv) + 0.010 * pulse * fluid.light;
        color = saturate(color * mix(0.68, 1.10, smoothstep(0.10, 0.92, whole.y)));

        // 颗粒打散大面积渐变上的条纹
        float grain = (fract(52.9829189 * fract(dot(position.xy, float2(0.06711056, 0.00583715)))) - 0.5) * (5.0 / 255.0);
        color = saturate(color + grain);
        return float4(mix(calm(fluid.backdrop.rgb, position.xy, fluid.resolution), color, fluid.strength), 1.0);
    }
    """
}
