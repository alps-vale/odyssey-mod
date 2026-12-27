package org.odyssey.proto.rig;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import org.odyssey.proto.Gpu;
import org.odyssey.proto.MotionFont;
import org.odyssey.proto.PanelScreen;
import org.odyssey.proto.Ui;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Rig implements ClientModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("proto");
    private static final String[] KINDS = {"draw", "build", "glyph", "bind", "upload", "submit"};
    private final Minecraft mc = Minecraft.getInstance();
    private PanelScreen panel;

    @Override
    public void onInitializeClient() {
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> Gpu.close());
        String script = System.getProperty("proto.rig", "");
        Thread.ofPlatform().daemon().name("rig").start(() -> {
            try {
                until("world", 60, () -> mc.level != null && mc.player != null && !Game.loading());
                Thread.sleep(4000);
                say("backend " + call(Game::backend));
                if (script.isEmpty()) {
                    call(() -> open());
                    return;
                }
                for (String step : script.split(",")) {
                    say("step " + step);
                    run(step);
                }
                say("finished");
            } catch (Throwable failure) {
                LOG.error("[proto] FAILED", failure);
            }
            Ui.thaw();
            mc.execute(mc::stop);
        });
    }

    private void run(String step) throws Exception {
        switch (step.replaceAll("[:0-9].*", "")) {
            case "chat" -> chat();
            case "open" -> clipOpen();
            case "toggle" -> clipToggle();
            case "layers" -> layers();
            case "measure" -> measure(step.substring(7).replace(":", ""));
            case "reload" -> {
                show();
                Game.reload(List.of(), false);
                settle("reload");
            }
            case "wynn" -> {
                show();
                Game.reload(List.of("file/wynncraft.zip"), true);
                settle("wynn");
                call(() -> Game.show(null));
                chatLine();
                Thread.sleep(500);
                Game.shot("wynn-chat.png");
                show();
                Game.reload(List.of("file/wynncraft.zip"), false);
                settle("wynn-off");
            }
            case "break" -> {
                String pack = "file/broken-" + step.substring(6);
                show();
                chatLine();
                Game.reload(List.of(pack), true);
                settle("broken-" + step.substring(6));
                if (!Ui.failed) throw new IllegalStateException("the broken shader was accepted");
                Game.reload(List.of(pack), false);
                settle("repaired-" + step.substring(6));
                if (Ui.failed) throw new IllegalStateException("did not recover");
            }
            case "plain" -> {
                show();
                chatLine();
                Thread.sleep(1500);
                Game.shot("plain.png");
                if (!Ui.failed) throw new IllegalStateException("not in plain mode");
                Game.reload(List.of("file/" + System.getenv("START_PACK")), false);
                settle("plain-repaired");
                if (Ui.failed) throw new IllegalStateException("did not recover");
            }
            case "say" -> {
                call(() -> Game.show(null));
                chatLine();
                Thread.sleep(1000);
                Game.shot("chat.png");
                Thread.sleep(400);
                Game.shot("chat-later.png");
            }
            case "shot" -> {
                show();
                Thread.sleep(2000);
                Game.shot("panel.png");
                say("panel failed=%s quads=%d pages=%d".formatted(Ui.failed, Ui.QUADS.count, Gpu.pages()));
            }
            case "wait" -> Thread.sleep(3000);
            default -> throw new IllegalArgumentException(step);
        }
        Thread.sleep(300);
    }

    private void chatLine() throws Exception {
        MutableComponent line = Component.literal("[Guild] ").withStyle(Style.EMPTY.withColor(0x55FFFE));
        line.append(Component.literal("Notes").withStyle(Style.EMPTY.withColor(0xFFFFFF).withFont(new MotionFont(FontDescription.DEFAULT, 0))));
        line.append(Component.literal(" and ").withStyle(Style.EMPTY.withColor(0xA79FBC)));
        line.append(Component.literal("Ember").withStyle(Style.EMPTY.withColor(0xFFFFFF).withFont(new MotionFont(FontDescription.DEFAULT, 1))));
        line.append(Component.literal(": raid in five minutes ").withStyle(Style.EMPTY.withColor(0xFFFFFF)));
        line.append(Component.literal("*").withStyle(Style.EMPTY.withFont(new MotionFont(FontDescription.DEFAULT, MotionFont.EMOJI))));
        call(() -> Game.chat(line));
    }

    private void chat() throws Exception {
        call(() -> Game.show(null));
        chatLine();
        Ui.freeze(100);
        for (int i = 0; i < 60; i++) frame(100 + i / 30f, "chat-%03d.png".formatted(i));
        Ui.thaw();
        say("chat uploads=" + Ui.uploads + " failed=" + Ui.failed);
    }

    private Void open() {
        panel = new PanelScreen();
        Game.show(panel);
        return null;
    }

    private void show() throws Exception {
        if (panel == null) call(this::open);
        else call(() -> Game.show(panel));
        until("panel", 10, () -> !Game.loading());
        Thread.sleep(700);
    }

    private void clipOpen() throws Exception {
        Ui.freeze(200);
        call(this::open);
        for (int i = 0; i < 45; i++) frame(200 + i / 30f, "open-%03d.png".formatted(i));
    }

    private void clipToggle() throws Exception {
        call(() -> flip(0));
        int shot = 0;
        for (int i = 1; i <= 2; i++) frame(Ui.now() + 1 / 30f, "toggle-%03d.png".formatted(shot++));
        frame(Ui.now(), "interrupt-before.png");
        call(() -> flip(0));
        frame(Ui.now(), "interrupt-after.png");
        for (int i = 0; i < 26; i++) frame(Ui.now() + 1 / 30f, "toggle-%03d.png".formatted(shot++));
        for (int row = 0; row < 3; row++) {
            int target = row;
            call(() -> flip(target));
            for (int i = 0; i < 6; i++) frame(Ui.now() + 1 / 30f, "toggle-%03d.png".formatted(shot++));
        }
        for (int i = 0; i < 20; i++) frame(Ui.now() + 1 / 30f, "toggle-%03d.png".formatted(shot++));
        Ui.thaw();
    }

    private Void flip(int row) {
        panel.demo.flip(row);
        return null;
    }

    private void layers() throws Exception {
        show();
        call(() -> {
            panel.hover = true;
            panel.demo.dock(true);
            return Game.toast("Raid finished", "This toast must cover the panel");
        });
        Thread.sleep(1500);
        Game.shot("layers.png");
        call(() -> {
            panel.hover = false;
            panel.demo.dock(false);
            return null;
        });
    }

    private void measure(String mode) throws Exception {
        if (mode.equals("chat")) {
            call(() -> Game.show(null));
            chatLine();
        } else show();
        Thread.sleep(3000);
        long uploads = Ui.uploads, frame = Ui.frameBytes, quads = Ui.quadBytes, draws = Ui.draws, at = System.nanoTime();
        call(() -> {
            Probe.reset();
            Probe.on = true;
            return null;
        });
        if (mode.equals("toggle")) for (int i = 0; i < 20; i++) {
            int row = i % 5;
            call(() -> flip(row));
            Thread.sleep(200);
        }
        else Thread.sleep(4000);
        call(() -> {
            Probe.on = false;
            return null;
        });
        long n = Math.max(1, Ui.uploads - uploads);
        double seconds = (System.nanoTime() - at) * 1e-9;
        StringBuilder out = new StringBuilder("measure %s frames=%d fps=%.0f draws/frame=%.2f quads=%d timeBytes/frame=%.1f quadBytes/frame=%.1f"
            .formatted(mode, n, n / seconds, (Ui.draws - draws) / (double) n, Ui.QUADS.count, (Ui.frameBytes - frame) / (double) n, (Ui.quadBytes - quads) / (double) n));
        for (int i = 0; i < KINDS.length; i++)
            out.append("\n[proto]   cpu %s: %.1f calls, %.1f bytes, %.2f us per frame".formatted(KINDS[i], Probe.CALLS[i] / (double) n, Probe.BYTES[i] / (double) n, Probe.NANOS[i] / 1e3 / n));
        for (int i = 0; i < 5; i++) if (Probe.GPU_DRAWS[i] > 0)
            out.append("\n[proto]   gpu %s: %.2f us per draw, %d samples".formatted(i == 4 ? "glyphs" : "layer" + i, Probe.GPU_NANOS[i] / 1e3 / Probe.GPU_DRAWS[i], Probe.GPU_DRAWS[i]));
        say(out.toString());
    }

    private void settle(String name) throws Exception {
        Thread.sleep(500);
        Game.shot(name + "-during.png");
        until("reload", 90, () -> !Game.loading());
        Thread.sleep(1500);
        Game.shot(name + ".png");
        say("%s failed=%s quads=%d pages=%d".formatted(name, Ui.failed, Ui.QUADS.count, Gpu.pages()));
    }

    private void frame(float time, String name) throws Exception {
        long before = call(() -> {
            Ui.freeze(time);
            return Ui.uploads;
        });
        until("frame", 5, () -> Ui.uploads >= before + 3);
        Game.shot(name);
    }

    private <T> T call(Callable<T> work) throws Exception {
        return mc.submit(() -> {
            try {
                return work.call();
            } catch (Exception failure) {
                throw new RuntimeException(failure);
            }
        }).get();
    }

    private static void until(String what, int seconds, BooleanSupplier done) throws Exception {
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        while (!done.getAsBoolean()) {
            if (System.nanoTime() > end) throw new IllegalStateException("Timed out waiting for " + what);
            Thread.sleep(1);
        }
    }

    private static void say(String text) { LOG.info("[proto] {}", text); }
}
