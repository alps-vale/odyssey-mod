package org.odyssey.proto.rig;

import com.mojang.blaze3d.systems.RenderPass;
import org.lwjgl.opengl.GL33;

public final class Timer {
    private static final int SLOTS = 256;
    private static final int[] KINDS = new int[SLOTS], QUERIES = new int[SLOTS * 2];
    private static int next;

    private Timer() {}

    public static void begin(RenderPass pass, int kind) {
        if (!Probe.on) return;
        if (QUERIES[0] == 0) GL33.glGenQueries(QUERIES);
        int slot = next % SLOTS;
        if (next >= SLOTS && GL33.glGetQueryObjecti(QUERIES[slot * 2 + 1], GL33.GL_QUERY_RESULT_AVAILABLE) != 0)
            Probe.gpu(KINDS[slot], GL33.glGetQueryObjecti64(QUERIES[slot * 2 + 1], GL33.GL_QUERY_RESULT) - GL33.glGetQueryObjecti64(QUERIES[slot * 2], GL33.GL_QUERY_RESULT));
        KINDS[slot] = kind;
        GL33.glQueryCounter(QUERIES[slot * 2], GL33.GL_TIMESTAMP);
    }

    public static void close() {
        if (QUERIES[0] != 0) GL33.glDeleteQueries(QUERIES);
    }

    public static void end(RenderPass pass) {
        if (Probe.on && QUERIES[0] != 0) GL33.glQueryCounter(QUERIES[next++ % SLOTS * 2 + 1], GL33.GL_TIMESTAMP);
    }
}
