package org.odyssey.proto.rig;

import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

final class Game {
    private static final Minecraft MC = Minecraft.getInstance();

    private Game() {}

    static boolean loading() { return MC.getOverlay() != null; }

    static String backend() {
        var device = RenderSystem.getDevice();
        return device.getBackendName() + " on " + device.getRenderer() + " (" + device.getVersion() + ")";
    }

    static Void show(Screen screen) {
        MC.setScreen(screen);
        return null;
    }

    static Void chat(Component line) {
        MC.gui.getChat().addMessage(line);
        return null;
    }

    static Void toast(String title, String text) {
        SystemToast.add(MC.getToastManager(), new SystemToast.SystemToastId(6000), Component.literal(title), Component.literal(text));
        return null;
    }

    static void reload(List<String> packs, boolean enable) throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        MC.execute(() -> {
            var repository = MC.getResourcePackRepository();
            repository.reload();
            var selected = new ArrayList<>(repository.getSelectedIds());
            selected.removeAll(packs);
            if (enable) {
                if (!repository.getAvailableIds().containsAll(packs)) throw new IllegalStateException("Missing packs " + packs);
                selected.addAll(packs);
            }
            repository.setSelected(selected);
            MC.reloadResourcePacks();
            started.countDown();
        });
        started.await();
    }

    static void shot(String name) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        MC.execute(() -> Screenshot.grab(MC.gameDirectory, name, MC.getMainRenderTarget(), 1, text -> done.countDown()));
        done.await();
    }
}
