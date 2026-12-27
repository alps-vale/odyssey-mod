package org.odyssey.proto;

import com.mojang.blaze3d.font.GlyphInfo;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.gui.font.glyphs.BakedGlyph;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
import org.odyssey.proto.rig.Probe;

public final class MotionGlyph implements BakedGlyph {
    private static final Identifier EMOJI = Identifier.fromNamespaceAndPath("odyssey_ui_proto", "textures/emoji.png");
    private static final GlyphInfo EMOJI_INFO = GlyphInfo.simple(11);
    final BakedGlyph base;
    private final int role;
    private final Shown[] recent = new Shown[8];
    private int next;

    MotionGlyph(BakedGlyph base, int role) {
        this.base = base;
        this.role = role;
    }

    @Override
    public GlyphInfo info() { return role == MotionFont.EMOJI ? EMOJI_INFO : base.info(); }

    @Override
    public TextRenderable.Styled createGlyph(float x, float y, int color, int shadowColor, Style style, float bold, float shadow) {
        Probe.begin(Probe.GLYPH);
        TextRenderable.Styled shown = show(x, y, color, shadowColor, style, bold, shadow);
        Probe.end();
        return shown;
    }

    private TextRenderable.Styled show(float x, float y, int color, int shadowColor, Style style, float bold, float shadow) {
        if (role != MotionFont.EMOJI && !Ui.ready()) return base.createGlyph(x, y, color, shadowColor, style, bold, shadow);
        for (Shown shown : recent)
            if (shown != null && shown.x == x && shown.y == y && shown.color == color && shown.shadow == shadowColor && shown.style == style) return shown;
        TextRenderable.Styled inner = base.createGlyph(x, y, color, shadowColor, style, bold, shadow);
        return inner == null ? null : (recent[next++ & 7] = new Shown(inner, x, y, color, shadowColor, style, role));
    }

    private record Shown(TextRenderable.Styled inner, float x, float y, int color, int shadow, Style style, int role) implements TextRenderable.Styled {
        @Override
        public void render(Matrix4f pose, VertexConsumer out, int light, boolean flat) {
            boolean gpu = Ui.ready();
            if (gpu) Ui.upload();
            if (role != MotionFont.EMOJI) {
                inner.render(pose, out, gpu ? role | (Gpu.gray(inner) ? 1 << 16 : 0) : light, flat);
                return;
            }
            for (int i = 0; i < 4; i++) {
                int right = i / 2, down = (i + 1) / 2 % 2;
                out.addVertex(pose, x + right * 10, y - 1 + down * 10, 0).setColor(color | 0xFFFFFF).setUv(right / 8f, down).setLight(gpu ? role : light);
            }
        }

        @Override
        public RenderType renderType(Font.DisplayMode mode) { return inner.renderType(mode); }

        @Override
        public GpuTextureView textureView() {
            return role == MotionFont.EMOJI ? Minecraft.getInstance().getTextureManager().getTexture(EMOJI).getTextureView() : inner.textureView();
        }

        @Override
        public RenderPipeline guiPipeline() { return Ui.ready() ? Gpu.GLYPHS : role == MotionFont.EMOJI ? RenderPipelines.GUI_TEXT : inner.guiPipeline(); }

        @Override
        public float left() { return inner.left(); }

        @Override
        public float top() { return inner.top(); }

        @Override
        public float right() { return role == MotionFont.EMOJI ? x + 10 : inner.right(); }

        @Override
        public float bottom() { return inner.bottom(); }
    }
}
