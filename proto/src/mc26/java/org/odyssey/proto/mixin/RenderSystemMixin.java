package org.odyssey.proto.mixin;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.RenderPass;
import org.odyssey.proto.Gpu;
import org.odyssey.proto.Ui;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(RenderSystem.class)
abstract class RenderSystemMixin {
    @Inject(method = "bindDefaultUniforms", at = @At("TAIL"))
    private static void odyssey$bind(RenderPass pass, CallbackInfo info) { Gpu.bind(pass); }

    @Inject(method = "setCurrentPipelineCache", at = @At("TAIL"))
    private static void odyssey$reloaded(PipelineCache cache, CallbackInfoReturnable<PipelineCache> info) { Ui.recheck(); }
}
