package org.odyssey.proto.rig;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.commands.RenderPass;

public final class Timer {
    private static final int SLOTS = 256;
    private static final int[] KINDS = new int[SLOTS];
    private static GpuQueryPool pool;
    private static int next;

    private Timer() {}

    public static void begin(RenderPass pass, int kind) {
        if (!Probe.on) return;
        if (pool == null) pool = RenderSystem.getDevice().createTimestampQueryPool(SLOTS * 2);
        int slot = next % SLOTS;
        if (next >= SLOTS) {
            var from = pool.getValue(slot * 2);
            var to = pool.getValue(slot * 2 + 1);
            if (from.isPresent() && to.isPresent())
                Probe.gpu(KINDS[slot], (long) ((to.getAsLong() - from.getAsLong()) * RenderSystem.getDevice().getDeviceInfo().timestampPeriod()));
        }
        KINDS[slot] = kind;
        pass.writeTimestamp(pool, slot * 2);
    }

    public static void close() {
        if (pool != null) pool.close();
    }

    public static void end(RenderPass pass) {
        if (Probe.on && pool != null) pass.writeTimestamp(pool, next++ % SLOTS * 2 + 1);
    }
}
