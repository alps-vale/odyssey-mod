package org.odyssey.play.mixin

import net.minecraft.client.KeyboardHandler
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Invoker

@Mixin(KeyboardHandler::class)
interface KeyboardInvoker {
    @Invoker("keyPress")
    fun playKey(window: Long, action: Int, event: KeyEvent)

    @Invoker("charTyped")
    fun playCharacter(window: Long, event: CharacterEvent)
}
