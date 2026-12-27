package org.odyssey.proto.rig;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;

public final class Probe {
    public static final int DRAW = 0, BUILD = 1, GLYPH = 2, BIND = 3, UPLOAD = 4, SUBMIT = 5;
    private static final ThreadMXBean THREADS = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    public static final long[] BYTES = new long[6], NANOS = new long[6], CALLS = new long[6], GPU_NANOS = new long[5], GPU_DRAWS = new long[5];
    private static final long[] ALLOCATED = new long[8], STARTED = new long[8];
    private static final int[] KINDS = new int[8];
    private static int depth;
    public static volatile boolean on;

    private Probe() {}

    public static void begin(int kind) {
        if (!on) return;
        KINDS[depth] = kind;
        STARTED[depth] = System.nanoTime();
        ALLOCATED[depth++] = THREADS.getCurrentThreadAllocatedBytes();
    }

    public static void end() {
        if (!on || depth == 0) return;
        long bytes = THREADS.getCurrentThreadAllocatedBytes() - ALLOCATED[--depth], nanos = System.nanoTime() - STARTED[depth];
        BYTES[KINDS[depth]] += bytes;
        NANOS[KINDS[depth]] += nanos;
        CALLS[KINDS[depth]]++;
        if (depth == 0) return;
        BYTES[KINDS[depth - 1]] -= bytes;
        NANOS[KINDS[depth - 1]] -= nanos;
    }

    public static void gpu(int kind, long nanos) {
        if (!on) return;
        GPU_NANOS[kind] += nanos;
        GPU_DRAWS[kind]++;
    }

    public static void reset() {
        depth = 0;
        for (long[] all : new long[][] {BYTES, NANOS, CALLS, GPU_NANOS, GPU_DRAWS}) java.util.Arrays.fill(all, 0);
    }
}
