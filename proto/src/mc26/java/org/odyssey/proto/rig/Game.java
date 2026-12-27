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

    static boolean loading() { return MC.gui.overlay() != null; }

    static String backend() {
        var info = RenderSystem.getDevice().getDeviceInfo();
        return info.backendName() + " on " + info.name() + " (" + info.driverInfo() + ")";
    }

    static Void show(Screen screen) {
        MC.gui.setScreen(screen);
        return null;
    }

    static Void chat(Component line) {
        MC.gui.hud.getChat().addClientSystemMessage(line);
        return null;
    }

    static Void toast(String title, String text) {
        SystemToast.add(MC.gui.toastManager(), new SystemToast.SystemToastId(6000), Component.literal(title), Component.literal(text));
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
        MC.execute(() -> Screenshot.grab(MC.gameDirectory, name, MC.gameRenderer.mainRenderTarget(), 1, text -> done.countDown()));
        done.await();
    }
}
