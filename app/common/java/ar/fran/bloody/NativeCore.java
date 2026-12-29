package ar.fran.bloody;

import java.nio.charset.StandardCharsets;

/** The one door to the Blood core of each app: bytes in, bytes out. */
public final class NativeCore {
    static { System.loadLibrary("bridge"); }

    private NativeCore() {}

    /** Returns the bytes written to {@code out}, or a negative error code. -100: the core stopped. */
    public static native int call(int op, byte[] in, byte[] out);

    /** Text version of {@link #call}. The answer is null on failure and {@code error[0]} has the code. */
    public static String text(int op, String in, int capacity, int[] error) {
        byte[] out = new byte[capacity];
        int n = call(op, in.getBytes(StandardCharsets.UTF_8), out);
        if (error != null) error[0] = Math.min(n, 0);
        return n < 0 ? null : new String(out, 0, n, StandardCharsets.UTF_8);
    }
}
