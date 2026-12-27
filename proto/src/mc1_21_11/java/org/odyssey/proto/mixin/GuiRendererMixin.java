package org.odyssey.proto.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderPass;
import net.minecraft.client.gui.render.GuiRenderer;
import org.odyssey.proto.Gpu;
import org.odyssey.proto.rig.Timer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(GuiRenderer.class)
abstract class GuiRendererMixin {
    @Unique
    private RenderPipeline odyssey$pipeline;

    @ModifyArg(method = "executeDraw", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderPass;setPipeline(Lcom/mojang/blaze3d/pipeline/RenderPipeline;)V"))
    private RenderPipeline odyssey$remember(RenderPipeline pipeline) { return odyssey$pipeline = pipeline; }

    @WrapOperation(method = "executeDraw", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderPass;drawIndexed(IIII)V"))
    private void odyssey$instances(RenderPass pass, int base, int first, int indices, int instances, Operation<Void> draw) {
        int kind = Gpu.kind(odyssey$pipeline);
        if (kind >= 0) Gpu.bind(pass);
        if (kind >= 0) Timer.begin(pass, kind);
        boolean watched = Gpu.watch(kind);
        draw.call(pass, base, first, indices, kind < 0 ? instances : Gpu.instances(kind));
        if (watched) Gpu.unwatch();
        if (kind >= 0) Timer.end(pass);
    }
}
