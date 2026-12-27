package org.odyssey.proto;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.resources.Identifier;
import org.odyssey.proto.rig.Probe;
import org.odyssey.proto.rig.Timer;

public final class Gpu {
    public static final GuiPipeline[] LAYERS = {layer(0), layer(1), layer(2), layer(3)};
    public static final GuiPipeline GLYPHS = GuiPipeline.of(() -> pipeline("glyphs", true));
    private static final int[] COUNTS = new int[LAYERS.length];
    private static final GpuTextureView[] PAGES = new GpuTextureView[3];
    private static GpuBufferSlice frame, quads;

    private Gpu() {}

    private static GuiPipeline layer(int i) { return GuiPipeline.of(() -> pipeline("layer" + i, false)); }

    private static RenderPipeline pipeline(String name, boolean glyphs) {
        Identifier shader = Identifier.fromNamespaceAndPath("odyssey_ui_proto", "ui");
        BindGroupLayout.Builder uniforms = BindGroupLayout.builder().withUniform("UiFrame", UniformType.UNIFORM_BUFFER)
            .withUniform("Projection", UniformType.UNIFORM_BUFFER).withUniform("Sampler0", UniformType.COMBINED_IMAGE_SAMPLER);
        if (!glyphs) uniforms.withUniform("Sampler1", UniformType.COMBINED_IMAGE_SAMPLER).withUniform("Sampler2", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("UiQuads", UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_UINT);
        RenderPipeline.Builder builder = RenderPipeline.builder().withLocation(shader.withSuffix("/" + name)).withVertexShader(shader).withFragmentShader(shader)
            .withShaderDefine("MODERN").withBindGroupLayout(uniforms.build()).withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            .withVertexBinding(0, glyphs ? DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP : DefaultVertexFormat.POSITION_COLOR);
        return (glyphs ? builder.withShaderDefine("GLYPH") : builder).build();
    }

    public static boolean compile() {
        if (FabricLoader.getInstance().isModLoaded("vulkanmod")) return false;
        try {
            boolean good = compiles(GLYPHS);
            for (GuiPipeline layer : LAYERS) good = good && compiles(layer);
            return good;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static boolean compiles(GuiPipeline pipeline) {
        return RenderSystem.getCompiledPipelineNullable(pipeline.pipeline(), RenderPassLayouts.COLOR_ONLY.subpass(0)) != null;
    }

    public static int scale() { return Minecraft.getInstance().getWindow().getGuiScale(); }

    public static int frame(ByteBuffer data) {
        if (frame == null) frame = buffer("Odyssey UI frame", GpuBuffer.USAGE_UNIFORM, 32);
        return write(frame, data.rewind());
    }

    public static int quads(ByteBuffer data) {
        if (quads == null) quads = buffer("Odyssey UI quads", GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, Quads.MAX * Quads.BYTES);
        return write(new GpuBufferSlice(quads.buffer(), 0, data.remaining()), data);
    }

    public static void close() {
        if (frame != null) frame.buffer().close();
        if (quads != null) quads.buffer().close();
        frame = quads = null;
        Timer.close();
    }

    private static GpuBufferSlice buffer(String label, int usage, long size) {
        return RenderSystem.getDevice().createBuffer(() -> label, usage | GpuBuffer.USAGE_COPY_DST, size).slice();
    }

    private static int write(GpuBufferSlice target, ByteBuffer data) {
        int size = data.remaining();
        RenderSystem.getDevice().createCommandEncoder().writeToBuffer(target, data);
        return size;
    }

    public static void bind(RenderPass pass) {
        Probe.begin(Probe.BIND);
        if (frame != null) pass.setUniform("UiFrame", frame);
        if (quads != null) pass.setUniform("UiQuads", quads);
        Probe.end();
    }

    public static int kind(RenderPipeline pipeline) {
        Ui.hooked |= pipeline != null;
        if (pipeline == GLYPHS.pipeline()) return LAYERS.length;
        for (int i = 0; i < LAYERS.length; i++) if (pipeline == LAYERS[i].pipeline()) return i;
        return -1;
    }

    public static int instances(int kind) {
        Ui.drawn();
        return kind == LAYERS.length ? 1 : COUNTS[kind];
    }

    public static TextureSetup layer(int i, int count) {
        COUNTS[i] = count;
        var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        GpuTextureView a = PAGES[0], b = PAGES[1] == null ? a : PAGES[1], c = PAGES[2] == null ? a : PAGES[2];
        return new TextureSetup(a, b, c, sampler, sampler, sampler);
    }

    public static int page(TextRenderable glyph) {
        for (int i = 0; i < PAGES.length; i++) {
            if (PAGES[i] == null) PAGES[i] = glyph.textureView();
            if (PAGES[i] == glyph.textureView()) return i;
        }
        return -1;
    }

    public static boolean gray(TextRenderable glyph) { return glyph.guiPipeline() == GuiPipeline.TEXT_GRAYSCALE; }

    public static void clearPages() { java.util.Arrays.fill(PAGES, null); }

    public static int pages() {
        int n = 0;
        for (GpuTextureView page : PAGES) if (page != null) n++;
        return n;
    }

    public static boolean closed() {
        for (GpuTextureView page : PAGES) if (page != null && page.isClosed()) return true;
        return false;
    }
}
