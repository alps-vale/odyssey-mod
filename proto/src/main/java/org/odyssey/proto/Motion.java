package org.odyssey.proto;

public final class Motion {
    public static final int CUBIC = 1, SPRING = 2, BOUNCE = 3;

    private Motion() {}

    public static float offset(int curve, float t, float d, float x, float v) {
        if (curve == 0 || t >= d) return 0;
        if (curve == CUBIC) return x * (float) Math.pow(1 - t / d, 3);
        float w = 7 / d, decay = (float) Math.exp(-w * t);
        if (curve == SPRING) return (x + (v + w * x) * t) * decay;
        float r = 1.6f * w;
        return decay * (x * (float) Math.cos(r * t) + (v + w * x) / r * (float) Math.sin(r * t));
    }

    public static float speed(int curve, float t, float d, float x, float v) {
        if (curve == 0 || t >= d) return 0;
        if (curve == CUBIC) return -3 * x / d * (float) Math.pow(1 - t / d, 2);
        float w = 7 / d, decay = (float) Math.exp(-w * t);
        if (curve == SPRING) return (v + w * x) * decay - w * offset(curve, t, d, x, v);
        float r = 1.6f * w, s = (v + w * x) / r;
        return decay * r * (s * (float) Math.cos(r * t) - x * (float) Math.sin(r * t)) - w * offset(curve, t, d, x, v);
    }

    public static int mix(int from, int to, float k) {
        int out = 0;
        for (int shift = 0; shift < 32; shift += 8) {
            int a = from >>> shift & 255, b = to >>> shift & 255;
            out |= Math.round(a + (b - a) * k) << shift;
        }
        return out;
    }
}
