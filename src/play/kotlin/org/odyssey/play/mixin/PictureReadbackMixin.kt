package org.odyssey.play.mixin

import com.mojang.blaze3d.buffers.GpuBuffer
import com.mojang.blaze3d.opengl.GlCommandEncoder
import com.mojang.blaze3d.textures.GpuTexture
import org.odyssey.play.PlayControl
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.ModifyVariable

@Mixin(GlCommandEncoder::class)
abstract class PictureReadbackMixin {
    @ModifyVariable(
        method = ["copyTextureToBuffer(Lcom/mojang/blaze3d/textures/GpuTexture;Lcom/mojang/blaze3d/buffers/GpuBuffer;JLjava/lang/Runnable;IIIII)V"],
        at = At("HEAD"),
        argsOnly = true,
    )
    private fun `play$slowPicture`(
        ready: Runnable, texture: GpuTexture, buffer: GpuBuffer, offset: Long, original: Runnable,
        mip: Int, x: Int, y: Int, width: Int, height: Int,
    ): Runnable = PlayControl.slowed(texture, ready)
}
