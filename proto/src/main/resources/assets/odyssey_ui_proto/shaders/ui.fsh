#version 330
#ifdef MODERN
#extension GL_ARB_separate_shader_objects : require
#define AT(n) layout(location = n)
#else
#define AT(n)
#endif

layout(std140) uniform UiFrame { vec4 UiTime; vec4 UiScreen; };
uniform sampler2D Sampler0;
layout(location = 0) out vec4 fragColor;

#ifdef GLYPH
AT(0) in vec4 vColor;
AT(1) in vec2 vUv;
AT(2) in float vPhase;
AT(3) flat in ivec2 vRole;

void main() {
    vec2 uv = vUv;
    vec3 tint = vec3(1.0);
    if (vRole.x == 15) {
        uv.x += floor(mod(UiTime.y * 12.0, 8.0)) / 8.0;
    } else {
        float wave = 0.5 + 0.5 * sin(vPhase * 0.09 - UiTime.y * 3.1415927);
        tint = vRole.x == 0 ? mix(vec3(0.63, 0.45, 1.0), vec3(0.25, 0.92, 0.85), wave)
                            : mix(vec3(1.0, 0.55, 0.25), vec3(1.0, 0.9, 0.4), wave);
    }
    vec4 texel = textureLod(Sampler0, uv, 0.0);
    if (vRole.y == 1) texel = texel.rrrr;
    fragColor = texel * vec4(tint, 1.0) * vColor;
    if (fragColor.a < 0.1) discard;
}
#else
uniform sampler2D Sampler1;
uniform sampler2D Sampler2;
AT(0) in vec2 vLocal;
AT(1) in vec2 vPixel;
AT(2) flat in vec4 vShape;
AT(3) flat in vec4 vRadii;
AT(4) flat in vec4 vA;
AT(5) flat in vec4 vB;
AT(6) flat in vec4 vLine;
AT(7) flat in vec4 vParams;
AT(8) flat in vec4 vClip;
AT(9) flat in vec4 vTexels;
AT(10) flat in vec2 vPage;

float box(vec2 p, vec2 h, vec4 r) {
    float c = p.x > 0.0 ? (p.y > 0.0 ? r.z : r.y) : (p.y > 0.0 ? r.w : r.x);
    vec2 q = abs(p) - h + c;
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - c;
}

vec4 glyph(vec2 local) {
    vec2 edge = clamp(vShape.xy - abs(local) + 0.5, 0.0, 1.0);
    vec2 scale = (vTexels.zw - vTexels.xy) / (vShape.xy * 2.0);
    vec2 p = vTexels.xy + (local + vShape.xy) * scale - 0.5;
    p = floor(p) + 0.5 + clamp((fract(p) - 0.5) / scale + 0.5, 0.0, 1.0);
    p = clamp(p, vTexels.xy + 0.5, vTexels.zw - 0.5);
    vec4 c = vPage.x == 0.0 ? textureLod(Sampler0, p / vec2(textureSize(Sampler0, 0)), 0.0)
           : vPage.x == 1.0 ? textureLod(Sampler1, p / vec2(textureSize(Sampler1, 0)), 0.0)
                            : textureLod(Sampler2, p / vec2(textureSize(Sampler2, 0)), 0.0);
    if (vPage.y == 1.0) c = c.rrrr;
    c.a *= edge.x * edge.y;
    return c;
}

void main() {
    vec2 inside = min(vPixel - vClip.xy, vClip.zw - vPixel);
    vec4 color;
    if (vShape.z == 2.0) {
        color = glyph(vLocal) * vA;
        if (vParams.w > 0.0) {
            vec4 under = glyph(vLocal - vParams.w) * vec4(vA.rgb * 0.25, vA.a);
            float a = color.a + under.a * (1.0 - color.a);
            color = vec4((color.rgb * color.a + under.rgb * under.a * (1.0 - color.a)) / max(a, 0.001), a);
        }
    } else {
        float d = box(vLocal, vShape.xy, vRadii);
        if (vShape.z == 1.0) {
            float g = clamp(0.5 - d / (2.0 * max(vShape.w, 1.0)), 0.0, 1.0);
            color = vec4(vA.rgb, vA.a * g * g * (3.0 - 2.0 * g));
        } else {
            vec2 dir = vec2(cos(vParams.y), sin(vParams.y));
            float g = dot(vLocal, dir) / max(dot(vShape.xy, abs(dir)), 1.0) * 0.5 + 0.5;
            if (vParams.z > 0.0) g = 0.5 - 0.5 * cos(6.2831853 * (g - UiTime.y * vParams.z));
            color = mix(vA, vB, g);
            float line = clamp(d + vParams.x + 0.5, 0.0, 1.0);
            if (vShape.z == 3.0) color.a *= line;
            else if (vParams.x > 0.0) color = vec4(mix(color.rgb, vLine.rgb, line * vLine.a), max(color.a, line * vLine.a));
            color.a *= clamp(0.5 - d, 0.0, 1.0);
        }
        color.rgb += (fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715)))) - 0.5) / 255.0;
    }
    color.a *= clamp(min(inside.x, inside.y) + 0.5, 0.0, 1.0);
    if (color.a <= 0.0) discard;
    fragColor = color;
}
#endif
