package org.odyssey.proto;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class Quads {
    public static final int FILL = 0, GLOW = 1, GLYPH = 2, RING = 3;
    public static final int BYTES = 80, MAX = 819;
    public final ByteBuffer data = ByteBuffer.allocateDirect(BYTES * MAX).order(ByteOrder.nativeOrder());
    public int count;

    public void clear() {
        data.clear();
        count = 0;
    }

    public Quads add(int kind, float x, float y, float w, float h, int color) {
        if (count == MAX) throw new IllegalStateException("Too many quads");
        data.position(count++ * BYTES);
        for (int i = 0; i < 20; i++) word(i, 0);
        real(0, x).real(1, y).real(2, w).real(3, h);
        return word(9, -1).word(10, kind).colors(color, color).from(color, color);
    }

    public Quads radius(float r) { return word(4, Math.round(r * 2) * 0x01010101); }
    public Quads colors(int a, int b) { return word(6, a).word(7, b); }
    public Quads from(int a, int b) { return word(18, a).word(19, b); }
    public Quads flow(float degrees, float speed) { return or(10, Math.round(degrees / 360 * 255) << 20).or(11, Math.round(speed * 32)); }
    public Quads line(float width, int color) { return or(10, Math.round(width * 4) << 12).word(5, color); }
    public Quads soft(int pixels) { return or(10, pixels << 4); }
    public Quads pulse(float speed) { return or(11, Math.round(speed * 32) << 8); }
    public Quads clip(int x0, int y0, int x1, int y1) { return word(8, pair(x0 * 8, y0 * 8)).word(9, pair(x1 * 8, y1 * 8)); }
    public Quads motion(int curve, float start, float duration, float dx, float dy) {
        return real(12, start).real(13, duration).word(14, pair(dx * 8, dy * 8)).word(15, curve | 255 << 8);
    }
    public Quads fade() { return word(15, data.getInt(data.position() + 60) & 255); }
    public Quads velocity(float vx, float vy) { return word(16, pair(vx, vy)); }
    public Quads grow(float dw, float dh) { return word(17, pair(dw * 8, dh * 8)); }
    public Quads glyph(int u0, int v0, int u1, int v1, int page, boolean gray, float shadow) {
        return word(4, pair(u0, v0)).word(5, pair(u1, v1)).or(10, page << 28 | (gray ? 1 << 30 : 0)).or(11, Math.round(shadow) << 16);
    }

    public int kind(int quad) { return data.getInt(quad * BYTES + 40) & 15; }
    public int color(int quad) { return data.getInt(quad * BYTES + 24); }
    public int edge(int quad, int side) {
        float v = data.getFloat(quad * BYTES + side % 2 * 4);
        return Math.round(side < 2 ? v : v + data.getFloat(quad * BYTES + side * 4));
    }

    private Quads word(int i, int v) { data.putInt(data.position() + i * 4, v); return this; }
    private Quads or(int i, int v) { return word(i, data.getInt(data.position() + i * 4) | v); }
    private Quads real(int i, float v) { return word(i, Float.floatToRawIntBits(v)); }
    private static int pair(float a, float b) { return Math.round(a) & 0xFFFF | Math.round(b) << 16; }
}
