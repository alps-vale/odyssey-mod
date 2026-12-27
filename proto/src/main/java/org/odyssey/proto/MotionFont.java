package org.odyssey.proto;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.gui.GlyphSource;
import net.minecraft.client.gui.font.glyphs.BakedGlyph;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.util.RandomSource;

public record MotionFont(FontDescription base, int role) implements FontDescription {
    public static final int EMOJI = 15;
    private static final Map<MotionFont, Source> SOURCES = new HashMap<>();

    public GlyphSource wrap(GlyphSource source) {
        Source known = SOURCES.get(this);
        if (known == null || known.base != source) {
            SOURCES.put(this, known = new Source(source, role, new Int2ObjectOpenHashMap<>()));
            Ui.recheck();
        }
        return known;
    }

    private record Source(GlyphSource base, int role, Int2ObjectOpenHashMap<MotionGlyph> glyphs) implements GlyphSource {
        @Override
        public BakedGlyph getGlyph(int codepoint) {
            BakedGlyph glyph = base.getGlyph(codepoint);
            MotionGlyph known = glyphs.get(codepoint);
            if (known == null || known.base != glyph) glyphs.put(codepoint, known = new MotionGlyph(glyph, role));
            return known;
        }

        @Override
        public BakedGlyph getRandomGlyph(RandomSource random, int width) { return base.getRandomGlyph(random, width); }
    }
}
