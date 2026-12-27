package org.odyssey.proto;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.TextureFormat;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.nio.ByteBuffer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.lwjgl.opengl.GL33;
import org.odyssey.proto.rig.Probe;
import org.odyssey.proto.rig.Timer;

public final class Gpu {
    public static final RenderPipeline[] LAYERS = {layer(0), layer(1), layer(2), layer(3)};
    public static final RenderPipeline GLYPHS = pipeline("glyphs", true);
    private static final int[] COUNTS = new int[LAYERS.length];
    private static final GpuTextureView[] PAGES = new GpuTextureView[3];
    private static GpuBufferSlice frame, quads;
    private static int query;
    private static long since;
    private static boolean seen;

    private Gpu() {}

    private static RenderPipeline layer(int i) { return pipeline("layer" + i, false); }

    private static RenderPipeline pipeline(String name, boolean glyphs) {
        Identifier shader = Identifier.fromNamespaceAndPath("odyssey_ui_proto", "ui");
        RenderPipeline.Builder builder = RenderPipeline.builder().withLocation(shader.withSuffix("/" + name)).withVertexShader(shader).withFragmentShader(shader)
            .withUniform("UiFrame", UniformType.UNIFORM_BUFFER).withUniform("Projection", UniformType.UNIFORM_BUFFER).withSampler("Sampler0")
            .withBlend(BlendFunction.TRANSLUCENT).withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST).withDepthWrite(false)
            .withVertexFormat(glyphs ? DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP : DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.QUADS);
        if (glyphs) return builder.withShaderDefine("GLYPH").build();
        return builder.withSampler("Sampler1").withSampler("Sampler2").withUniform("UiQuads", UniformType.TEXEL_BUFFER, TextureFormat.RGBA8).build();
    }

    public static boolean compile() {
        seen = false;
        since = 0;
        if (FabricLoader.getInstance().isModLoaded("vulkanmod")) return false;
        try {
            boolean good = compiles(GLYPHS);
            for (RenderPipeline layer : LAYERS) good = good && compiles(layer);
            return good;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static boolean compiles(RenderPipeline pipeline) {
        return RenderSystem.getDevice().precompilePipeline(pipeline).isValid();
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

    public static boolean watch(int kind) {
        if (seen || kind != 0) return false;
        if (query == 0) query = GL33.glGenQueries();
        else if (since == 0) since = System.nanoTime();
        else if (GL33.glGetQueryObjecti(query, GL33.GL_QUERY_RESULT_AVAILABLE) == 0) return false;
        else if (GL33.glGetQueryObjecti(query, GL33.GL_QUERY_RESULT) > 0) seen = true;
        else if (System.nanoTime() - since > 1_000_000_000L) seen = Ui.failed = true;
        if (!seen) GL33.glBeginQuery(GL33.GL_SAMPLES_PASSED, query);
        return !seen;
    }

    public static void unwatch() { GL33.glEndQuery(GL33.GL_SAMPLES_PASSED); }

    public static int kind(RenderPipeline pipeline) {
        Ui.hooked |= pipeline != null;
        if (pipeline == GLYPHS) return LAYERS.length;
        for (int i = 0; i < LAYERS.length; i++) if (pipeline == LAYERS[i]) return i;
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

    public static boolean gray(TextRenderable glyph) { return glyph.guiPipeline() == RenderPipelines.GUI_TEXT_INTENSITY; }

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
