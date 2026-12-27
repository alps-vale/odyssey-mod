package org.odyssey.proto;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.odyssey.proto.rig.Probe;

public final class Ui {
    private static final long START = System.nanoTime();
    private static final ByteBuffer FRAME = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder());
    public static final Quads QUADS = new Quads();
    public static boolean dirty, hooked, failed;
    public static float frozen = -1;
    private static boolean uploaded, checked;
    public static long uploads, frameBytes, quadBytes, draws;

    private Ui() {}

    public static float now() {
        return frozen >= 0 ? frozen : (System.nanoTime() - START) * 1e-9f;
    }

    public static boolean ready() {
        if (!checked) {
            checked = true;
            failed = !Gpu.compile();
        }
        return hooked && !failed;
    }

    public static void recheck() { checked = false; }

    public static void upload() {
        if (uploaded) return;
        uploaded = true;
        uploads++;
        Probe.begin(Probe.UPLOAD);
        float now = now();
        FRAME.putFloat(0, now).putFloat(4, now % 32).putFloat(16, 1f / Gpu.scale());
        frameBytes += Gpu.frame(FRAME);
        if (dirty) quadBytes += Gpu.quads(QUADS.data.clear().limit(QUADS.count * Quads.BYTES));
        dirty = false;
        Probe.end();
    }

    public static void drawn() {
        uploaded = false;
        draws++;
    }
}
