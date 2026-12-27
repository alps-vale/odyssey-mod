package org.odyssey.proto.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.commands.RenderPass;
import net.minecraft.client.gui.render.GuiRenderer;
import org.odyssey.proto.Gpu;
import org.odyssey.proto.rig.Timer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(GuiRenderer.class)
abstract class GuiRendererMixin {
    @WrapOperation(method = "executeDraw", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/commands/RenderPass;drawIndexed(IIIII)V"))
    private void odyssey$instances(RenderPass pass, int indices, int instances, int first, int base, int firstInstance, Operation<Void> draw,
            @Local RenderPipeline pipeline) {
        int kind = Gpu.kind(pipeline);
        if (kind >= 0) Gpu.bind(pass);
        if (kind >= 0) Timer.begin(pass, kind);
        draw.call(pass, indices, kind < 0 ? instances : Gpu.instances(kind), first, base, firstInstance);
        if (kind >= 0) Timer.end(pass);
    }
}
