package org.odyssey.proto;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.odyssey.proto.rig.Probe;

public class PanelScreen extends Screen {
    public final Demo demo = new Demo(font);
    private final Canvas canvas = new Canvas();
    public boolean hover;

    public PanelScreen() { super(Component.literal("Odyssey")); }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        canvas.graphics = graphics;
        Probe.begin(Probe.DRAW);
        demo.draw(canvas, width, height);
        Probe.end();
        if (hover) graphics.setTooltipForNextFrame(font, Component.literal("This tooltip must cover the panel"), width - 190, 90);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean twice) { return demo.click(event.x(), event.y()); }

    @Override
    public boolean isPauseScreen() { return false; }
}
