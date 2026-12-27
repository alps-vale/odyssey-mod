package org.odyssey.proto;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;

public final class Demo {
    private static final int LILAC = 0xFF8A6BFF, TEAL = 0xFF35D0C0, OFF = 0xFF3A3150, INK = 0xFFF4EFFF, DIM = 0xFFA79FBC;
    private static final String[] ROWS = {"Animated names", "Role badges", "Emoji \u263A \u6F22\u5B57", "Mention sound", "Reduced motion"};
    public final Toggle[] toggles = new Toggle[ROWS.length];
    private final List<Label> labels = new ArrayList<>();
    private final Quads quads = Ui.QUADS;
    private final Font font;
    private final float opened = Ui.now();
    private int width, height, s, x0, y0, split;
    private boolean stale = true, wasGpu, corner;

    record Label(Component text, float x, float y, int size, int color) {}

    public static final class Toggle {
        public boolean on;
        float start = -1, x, v;
        int fromA = OFF, fromB = OFF;

        public void flip(float now, float travel) {
            float t = now - start, k = 1 - Math.clamp(Motion.offset(Motion.BOUNCE, t, .6f, 1, 0), 0, 1);
            fromA = Motion.mix(fromA, on ? LILAC : OFF, k);
            fromB = Motion.mix(fromB, on ? TEAL : OFF, k);
            float past = Motion.offset(Motion.BOUNCE, t, .6f, x, v);
            v = Motion.speed(Motion.BOUNCE, t, .6f, x, v);
            x = past + (on ? travel : -travel);
            on = !on;
            start = now;
        }
    }

    public Demo(Font font) {
        this.font = font;
        for (int i = 0; i < toggles.length; i++) toggles[i] = new Toggle();
    }

    public void flip(int i) {
        toggles[i].flip(Ui.now(), 11 * s);
        stale = true;
    }

    public void dock(boolean corner) {
        this.corner = corner;
        stale = true;
    }

    public boolean click(double x, double y) {
        for (int i = 0; i < ROWS.length; i++) {
            if (x * s >= x0 + 256 * s && x * s < x0 + 288 * s && y * s >= y0 + (44 + i * 25) * s && y * s < y0 + (66 + i * 25) * s) {
                flip(i);
                return true;
            }
        }
        return false;
    }

    public void draw(Canvas canvas, int guiWidth, int guiHeight) {
        int scale = Gpu.scale();
        boolean closed = Gpu.closed();
        if (closed) Ui.recheck();
        boolean gpu = Ui.ready();
        if (stale || closed || gpu != wasGpu || guiWidth != width || guiHeight != height || scale != s) {
            wasGpu = gpu;
            width = guiWidth;
            height = guiHeight;
            s = scale;
            layout();
        }
        if (gpu) canvas.layer(0, 0, split);
        else for (int i = 0; i < split; i++) plain(canvas, i);
        for (int i = 0; i < labels.size(); i++) {
            Label label = labels.get(i);
            canvas.text(font, label.text, label.x / s, label.y / s, label.size, label.color);
        }
        canvas.item(x0 / s + 262, y0 / s + 9);
        if (gpu) canvas.layer(1, split, quads.count - split);
        else for (int i = split; i < quads.count; i++) plain(canvas, i);
    }

    private void plain(Canvas canvas, int i) {
        if (quads.kind(i) == Quads.FILL)
            canvas.fill(quads.edge(i, 0) / s, quads.edge(i, 1) / s, quads.edge(i, 2) / s, quads.edge(i, 3) / s, quads.color(i));
    }

    private void layout() {
        stale = false;
        Ui.dirty = true;
        quads.clear();
        labels.clear();
        Gpu.clearPages();
        int w = 300 * s, h = 180 * s;
        x0 = corner ? width * s - w - 6 * s : (width * s - w) / 2;
        y0 = corner ? 6 * s : (height * s - h) / 2;
        enter(quads.add(Quads.GLOW, x0, y0 + 6 * s, w, h, 0xC0000000).radius(9 * s).soft(16 * s), 0);
        enter(quads.add(Quads.GLOW, x0, y0, w, h, 0x708A6BFF).radius(9 * s).soft(8 * s).pulse(.25f), 0);
        enter(quads.add(Quads.FILL, x0, y0, w, h, 0).colors(0xF8191426, 0xF8100C1C).from(0xF8191426, 0xF8100C1C).radius(9 * s).flow(90, 0), 0);
        enter(quads.add(Quads.RING, x0, y0, w, h, 0).colors(LILAC, TEAL).from(LILAC, TEAL).radius(9 * s).line(.75f * s, 0).flow(30, .25f), 0);
        text("Odyssey", x0 + 14 * s, y0 + 12 * s, 2, INK, 1);
        text("Settings", x0 + 104 * s, y0 + 19 * s, 1, DIM, 1);
        for (int i = 0; i < ROWS.length; i++) {
            int y = y0 + (42 + i * 25) * s, bx = x0 + 258 * s, by = y + 5 * s;
            Toggle toggle = toggles[i];
            enter(quads.add(Quads.FILL, x0 + 12 * s, y, w - 24 * s, 22 * s, 0xFF241D35).radius(5 * s).line(s / 2f, 0x30FFFFFF), i + 1);
            text(ROWS[i], x0 + 20 * s, y + 7 * s, 1, INK, i + 1);
            int a = toggle.on ? LILAC : OFF, b = toggle.on ? TEAL : OFF;
            boolean moved = toggle.start >= 0;
            Quads track = quads.add(Quads.FILL, bx, by, 23 * s, 12 * s, a).colors(a, b).radius(6 * s);
            if (moved) track.from(toggle.fromA, toggle.fromB).motion(Motion.BOUNCE, toggle.start, .6f, 0, 0);
            else enter(track, i + 1);
            Quads knob = quads.add(Quads.FILL, bx + (toggle.on ? 12 : 1) * s, by + s, 10 * s, 10 * s, 0xFFFFFFFF).radius(5 * s);
            if (moved) knob.motion(Motion.BOUNCE, toggle.start, .6f, toggle.x, 0).velocity(toggle.v, 0);
            else enter(knob, i + 1);
        }
        split = quads.count;
        quads.add(Quads.FILL, x0 + 272 * s, y0 + 17 * s, 14 * s, 10 * s, 0xFFFF5470).radius(5 * s)
            .motion(Motion.BOUNCE, opened + .5f, .6f, 0, 0).grow(-14 * s, -10 * s);
        text("7", x0 + 277 * s, y0 + 18 * s, 1, INK, 10);
    }

    private void enter(Quads quad, int step) {
        quad.motion(Motion.SPRING, opened + step * .06f, .55f, 0, 16 * s).fade();
    }

    private void text(String text, int x, int y, int size, int color, int step) {
        Component component = Component.literal(text).withStyle(style -> style.withFont(new FontDescription.Resource(Identifier.withDefaultNamespace(text.equals("Settings") ? "uniform" : "default"))));
        int px = size * s, before = quads.count;
        boolean[] fits = {Ui.ready()};
        font.prepareText(component.getVisualOrderText(), 0, 0, color, false, false, 0).visit(new Font.GlyphVisitor() {
            @Override
            public void acceptGlyph(TextRenderable.Styled glyph) {
                int at = Gpu.page(glyph);
                fits[0] &= at >= 0;
                if (fits[0]) glyph.render(new Matrix4f(), new Recorder(glyph, at, x, y, px, step), 0, true);
            }
        });
        if (fits[0]) return;
        quads.count = before;
        labels.add(new Label(component, x, y, size, color));
    }

    private final class Recorder implements VertexConsumer {
        private final int page, x, y, px, step, w, h;
        private final boolean gray;
        private final float[] v = new float[16];
        private int n = -1, color;

        Recorder(TextRenderable glyph, int page, int x, int y, int px, int step) {
            this.page = page;
            this.x = x;
            this.y = y;
            this.px = px;
            this.step = step;
            w = glyph.textureView().getWidth(0);
            h = glyph.textureView().getHeight(0);
            gray = Gpu.gray(glyph);
        }

        public VertexConsumer addVertex(float vx, float vy, float vz) {
            n = (n + 1) % 4;
            v[n * 4] = vx;
            v[n * 4 + 1] = vy;
            return this;
        }

        public VertexConsumer setUv(float u, float t) {
            v[n * 4 + 2] = u * w;
            v[n * 4 + 3] = t * h;
            if (n == 3) enter(quads.add(Quads.GLYPH, x + v[0] * px, y + v[1] * px, (v[8] - v[0]) * px, (v[9] - v[1]) * px, color)
                .glyph(Math.round(v[2]), Math.round(v[3]), Math.round(v[10]), Math.round(v[11]), page, gray, px), step);
            return this;
        }

        public VertexConsumer setColor(int r, int g, int b, int a) { return setColor(a << 24 | r << 16 | g << 8 | b); }
        public VertexConsumer setColor(int argb) { color = argb; return this; }
        public VertexConsumer setUv1(int u, int t) { return this; }
        public VertexConsumer setUv2(int u, int t) { return this; }
        public VertexConsumer setUv3(float u, float t) { return this; }
        public VertexConsumer setNormal(float nx, float ny, float nz) { return this; }
        public VertexConsumer setLineWidth(float width) { return this; }
    }
}
