package org.odyssey.proto;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.odyssey.proto.mixin.GraphicsAccessor;
import org.odyssey.proto.rig.Probe;

public final class Canvas {
    private static final ItemStack ITEM = new ItemStack(Items.DIAMOND_SWORD);
    private final Layer[] layers = new Layer[Gpu.LAYERS.length];
    public GuiGraphicsExtractor graphics;

    public void layer(int i, int first, int count) {
        Layer layer = layers[i];
        if (layer == null || layer.first() != first || layer.count() != count || Ui.dirty)
            layers[i] = layer = new Layer(Gpu.LAYERS[i], Gpu.layer(i, count), new ScreenRectangle(0, 0, graphics.guiWidth(), graphics.guiHeight()), first, count);
        Probe.begin(Probe.SUBMIT);
        ((GraphicsAccessor) graphics).odyssey$state().addGuiElement(layer);
        Probe.end();
    }

    public void fill(int x0, int y0, int x1, int y1, int color) { graphics.fill(x0, y0, x1, y1, color); }

    public void item(int x, int y) { 
        Probe.end();
        graphics.fakeItem(ITEM, x, y);
        Probe.begin(Probe.DRAW);
     }

    public void text(Font font, Component text, float x, float y, int size, int color) {
        graphics.pose().pushMatrix().translate(x, y).scale(size);
        graphics.text(font, text, 0, 0, color);
        graphics.pose().popMatrix();
    }
}
