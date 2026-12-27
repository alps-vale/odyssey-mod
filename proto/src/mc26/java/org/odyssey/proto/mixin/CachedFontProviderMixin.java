package org.odyssey.proto.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.gui.GlyphSource;
import net.minecraft.network.chat.FontDescription;
import org.odyssey.proto.MotionFont;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(targets = "net.minecraft.client.gui.font.FontManager$CachedFontProvider")
abstract class CachedFontProviderMixin {
    @WrapMethod(method = "getGlyphSource")
    private GlyphSource odyssey$motion(FontDescription font, Operation<GlyphSource> original) {
        return font instanceof MotionFont motion ? motion.wrap(original.call(motion.base())) : original.call(font);
    }
}
