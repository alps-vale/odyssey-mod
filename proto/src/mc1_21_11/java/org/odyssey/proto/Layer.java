package org.odyssey.proto;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.state.GuiElementRenderState;
import org.odyssey.proto.rig.Probe;

public record Layer(RenderPipeline pipeline, TextureSetup textureSetup, ScreenRectangle bounds, int first, int count) implements GuiElementRenderState {
    @Override
    public void buildVertices(VertexConsumer out) {
        Probe.begin(Probe.BUILD);
        Ui.upload();
        for (int i = 0; i < 4; i++) out.addVertex(i / 2, (i + 1) / 2 % 2, 0).setColor(first >> 8, first & 255, 0, 255);
        Probe.end();
    }

    @Override
    public ScreenRectangle scissorArea() { return null; }
}
