package org.odyssey.play.mixin

import net.minecraft.client.MouseHandler
import net.minecraft.client.input.MouseButtonInfo
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Invoker

@Mixin(MouseHandler::class)
interface MouseInvoker {
    @Invoker("onMove")
    fun playMove(window: Long, x: Double, y: Double)

    @Invoker("onButton")
    fun playButton(window: Long, button: MouseButtonInfo, action: Int)

    @Invoker("onScroll")
    fun playScroll(window: Long, x: Double, y: Double)
}
