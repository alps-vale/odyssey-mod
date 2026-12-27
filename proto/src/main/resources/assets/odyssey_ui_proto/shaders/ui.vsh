#version 330
#ifdef MODERN
#extension GL_ARB_separate_shader_objects : require
#define AT(n) layout(location = n)
#define INSTANCE gl_InstanceIndex
#else
#define AT(n)
#define INSTANCE gl_InstanceID
#endif

layout(std140) uniform UiFrame { vec4 UiTime; vec4 UiScreen; };
layout(std140) uniform Projection { mat4 ProjMat; };

AT(0) in vec3 Position;
AT(1) in vec4 Color;

#ifdef GLYPH
AT(2) in vec2 UV0;
AT(3) in ivec2 UV2;

AT(0) out vec4 vColor;
AT(1) out vec2 vUv;
AT(2) out float vPhase;
AT(3) flat out ivec2 vRole;

void main() {
    vColor = Color;
    vUv = UV0;
    vPhase = Position.x;
    vRole = UV2;
    gl_Position = ProjMat * vec4(Position.xy, -6000.0, 1.0);
}
#else
#ifdef MODERN
uniform usamplerBuffer UiQuads;
uvec4 words(int at) { return texelFetch(UiQuads, at); }
#else
uniform samplerBuffer UiQuads;
uint word(int at) {
    uvec4 b = uvec4(texelFetch(UiQuads, at) * 255.0 + 0.5);
    return b.x | b.y << 8 | b.z << 16 | b.w << 24;
}
uvec4 words(int at) { return uvec4(word(at * 4), word(at * 4 + 1), word(at * 4 + 2), word(at * 4 + 3)); }
#endif

AT(0) out vec2 vLocal;
AT(1) out vec2 vPixel;
AT(2) flat out vec4 vShape;
AT(3) flat out vec4 vRadii;
AT(4) flat out vec4 vA;
AT(5) flat out vec4 vB;
AT(6) flat out vec4 vLine;
AT(7) flat out vec4 vParams;
AT(8) flat out vec4 vClip;
AT(9) flat out vec4 vTexels;
AT(10) flat out vec2 vPage;

vec4 rgba(uint c) { return vec4(uvec4(c >> 16, c >> 8, c, c >> 24) & 255u) / 255.0; }
vec2 pair(uint v) { return vec2(float(int(v << 16) >> 16), float(int(v) >> 16)); }
vec2 upair(uint v) { return vec2(v & 65535u, v >> 16); }
float byte(uint v, int shift) { return float((v >> shift) & 255u); }

vec2 offset(uint curve, float t, float d, vec2 x, vec2 v) {
    if (curve == 0u || t >= d) return vec2(0.0);
    if (curve == 1u) { float k = 1.0 - t / d; return x * k * k * k; }
    float w = 7.0 / d;
    if (curve == 2u) return (x + (v + w * x) * t) * exp(-w * t);
    float r = 1.6 * w;
    return exp(-w * t) * (x * cos(r * t) + (v + w * x) / r * sin(r * t));
}

void main() {
    int at = (int(Color.r * 255.0 + 0.5) * 256 + int(Color.g * 255.0 + 0.5) + INSTANCE) * 5;
    uvec4 q0 = words(at), q1 = words(at + 1), q2 = words(at + 2), q3 = words(at + 3), q4 = words(at + 4);
    uint kind = q2.z & 15u, curve = q3.w & 255u;
    float soft = byte(q2.z, 4), shadow = byte(q2.w, 16);
    float t = max(UiTime.x - uintBitsToFloat(q3.x), 0.0), d = uintBitsToFloat(q3.y);
    float k = clamp(1.0 - offset(curve, t, d, vec2(1.0), vec2(0.0)).x, 0.0, 1.0);

    vec4 rect = uintBitsToFloat(q0);
    vec2 grow = offset(curve, t, d, pair(q4.y) / 8.0, vec2(0.0));
    rect.xy += offset(curve, t, d, pair(q3.z) / 8.0, pair(q4.x)) - grow * 0.5;
    rect.zw += grow;

    float spread = kind == 1u ? soft * 1.5 : kind == 2u ? shadow + 1.0 : 1.0;
    vClip = vec4(upair(q2.x), upair(q2.y)) / 8.0;
    vec2 lo = max(rect.xy - spread, vClip.xy - 0.5), hi = min(rect.xy + rect.zw + spread, vClip.zw + 0.5);
    vPixel = mix(lo, max(lo, hi), Position.xy);
    vLocal = vPixel - rect.xy - rect.zw * 0.5;

    vShape = vec4(rect.zw * 0.5, float(kind), soft);
    vRadii = vec4(byte(q1.x, 0), byte(q1.x, 8), byte(q1.x, 16), byte(q1.x, 24)) * 0.5;
    vTexels = vec4(upair(q1.x), upair(q1.y));
    vPage = vec2(float((q2.z >> 28) & 3u), float((q2.z >> 30) & 1u));
    float alpha = mix(byte(q3.w, 8) / 255.0, 1.0, k);
    vA = mix(rgba(q4.z), rgba(q1.z), k) * vec4(1.0, 1.0, 1.0, alpha);
    vB = mix(rgba(q4.w), rgba(q1.w), k) * vec4(1.0, 1.0, 1.0, alpha);
    vLine = rgba(q1.y) * vec4(1.0, 1.0, 1.0, alpha);
    float pulse = byte(q2.w, 8) / 32.0;
    if (pulse > 0.0) vA.a *= 0.7 + 0.3 * sin(6.2831853 * pulse * UiTime.y);
    vParams = vec4(byte(q2.z, 12) * 0.25, byte(q2.z, 20) / 255.0 * 6.2831853, byte(q2.w, 0) / 32.0, shadow);
    gl_Position = ProjMat * vec4(vPixel * UiScreen.x, -6000.0, 1.0);
}
#endif
