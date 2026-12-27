package org.odyssey.play.mixin

import net.minecraft.client.GuiMessage
import net.minecraft.client.gui.components.ChatComponent
import org.odyssey.play.PlayControl
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(ChatComponent::class)
abstract class ChatTranscriptMixin {
    @Inject(method = ["addMessageToQueue"], at = [At("HEAD")])
    private fun `play$record`(message: GuiMessage, callback: CallbackInfo) =
        PlayControl.record("game", message.content().string)
}
