package ar.fran.bloody.vacuum;

import ar.fran.bloody.NativeCore;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** A map from the relay. Positions are in cells from the top left of the whole map. */
final class MapData {
    static final class Label { String id, name; float x, y; }
    /** The used part of the map, drawn {@code scale} pixels per cell. */
    static final class Picture { int x, y, width, height, scale; int[] pixels; }

    int width, height;
    private byte[] cells;
    final List<Label> rooms = new ArrayList<>();
    float[] dock, robot;
    /** Runs of x, y pairs. */
    final List<float[]> path = new ArrayList<>();

    /** Null when it is not a map or its cells do not fit its size. */
    static MapData read(String json) {
        byte[] in = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] out = new byte[in.length * 2 + 8192];
        int n = NativeCore.call(Core.MAP, in, out);
        if (n < 0) return null;
        MapData m = new MapData();
        try {
            for (String line : new String(out, 0, n, java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                String[] f = line.split("\t", -1);
                switch (f[0]) {
                    case "size":
                        m.width = Integer.parseInt(f[1]);
                        m.height = Integer.parseInt(f[2]);
                        break;
                    case "room": {
                        Label l = new Label();
                        l.id = f[1];
                        l.x = Integer.parseInt(f[2]) / 10f;
                        l.y = Integer.parseInt(f[3]) / 10f;
                        l.name = f[4];
                        m.rooms.add(l);
                        break;
                    }
                    case "dock":
                    case "robot": {
                        float[] p = {Integer.parseInt(f[1]) / 10f, Integer.parseInt(f[2]) / 10f};
                        if (f[0].equals("dock")) m.dock = p;
                        else m.robot = p;
                        break;
                    }
                    case "path":
                        for (String run : f[1].split("\\|")) {
                            List<Float> points = new ArrayList<>();
                            for (String p : run.split(";")) {
                                int comma = p.indexOf(',');
                                if (comma < 0) continue;
                                points.add(Integer.parseInt(p.substring(0, comma)) / 10f);
                                points.add(Integer.parseInt(p.substring(comma + 1)) / 10f);
                            }
                            float[] a = new float[points.size()];
                            for (int i = 0; i < a.length; i++) a[i] = points.get(i);
                            if (a.length >= 4) m.path.add(a);
                        }
                        break;
                    case "cells":
                        m.cells = inflate(Base64.getDecoder().decode(f[1]), m.width * m.height);
                        break;
                    default:
                }
            }
        } catch (RuntimeException | DataFormatException e) {
            return null;
        }
        return m.cells == null ? null : m;
    }

    private static byte[] inflate(byte[] packed, int size) throws DataFormatException {
        Inflater z = new Inflater();
        try {
            z.setInput(packed);
            byte[] out = new byte[size];
            int n = 0;
            while (n < size && !z.finished()) {
                int got = z.inflate(out, n, size - n);
                if (got == 0 && (z.needsInput() || z.needsDictionary())) break;
                n += got;
            }
            // Exactly width x height, no more and no less.
            return n == size && (z.finished() || z.inflate(new byte[1]) == 0 && z.finished()) ? out : null;
        } finally {
            z.end();
        }
    }

    boolean sameRooms(MapData o) {
        return width == o.width && height == o.height && java.util.Arrays.equals(cells, o.cells);
    }

    /** {@code colors}: ARGB by cell value. Null when the core could not draw it. */
    Picture picture(int[] colors) {
        ByteBuffer in = ByteBuffer.allocate(1028 + cells.length).order(ByteOrder.LITTLE_ENDIAN);
        in.putShort((short) width).putShort((short) height);
        for (int c : colors) in.putInt(c);
        in.put(cells);
        int most = (int) Math.min((long) width * height * 16, 4_000_000);
        byte[] out = new byte[10 + 4 * most];
        int n = NativeCore.call(Core.PICTURE, in.array(), out);
        if (n < 10) return null;
        ByteBuffer b = ByteBuffer.wrap(out, 0, n);
        Picture p = new Picture();
        p.x = b.getShort() & 0xffff;
        p.y = b.getShort() & 0xffff;
        p.width = b.getShort() & 0xffff;
        p.height = b.getShort() & 0xffff;
        p.scale = b.getShort() & 0xffff;
        p.pixels = new int[(n - 10) / 4];
        b.asIntBuffer().get(p.pixels);
        return p;
    }

    /** The room id under a point or within {@code reach} cells of it; 0 for none. */
    int roomAt(float x, float y, int reach) {
        if (x < 0 || y < 0 || x >= width || y >= height) return 0;
        ByteBuffer in = ByteBuffer.allocate(10 + cells.length).order(ByteOrder.LITTLE_ENDIAN);
        in.putShort((short) width).putShort((short) height).putShort((short) x).putShort((short) y)
                .putShort((short) reach).put(cells);
        byte[] out = new byte[8];
        int n = NativeCore.call(Core.ROOM_AT, in.array(), out);
        return n <= 0 ? 0 : Integer.parseInt(new String(out, 0, n, java.nio.charset.StandardCharsets.US_ASCII));
    }
}
