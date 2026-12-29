package ar.fran.bloody.vacuum;

import ar.fran.bloody.NativeCore;
import java.nio.charset.StandardCharsets;

/** Calls into the Blood core; the ops are listed at the top of door.blood. */
final class Core {
    static final int STATE = 1, BUTTONS = 2, MAP = 3, PICTURE = 4, ROOM_AT = 5, ORDER = 6, RESULT = 7,
            PAIR_LINK = 8, PAIR_TYPED = 9, PAIR_BODY = 10, PAIR_SECRET = 11, AGE = 12, ALLOWED = 13, QR = 14, BUSY = 15, NEWS = 16;

    private Core() {}

    /** Null when the core refused the input. */
    static String run(int op, String in) {
        byte[] bytes = in.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[bytes.length * 2 + 8192];
        int n = NativeCore.call(op, bytes, out);
        return n < 0 ? null : new String(out, 0, n, StandardCharsets.UTF_8);
    }

    /** A value that goes into a tab or line separated request. */
    static String plain(String s) {
        return s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }
}
