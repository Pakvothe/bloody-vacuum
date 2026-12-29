package ar.fran.bloody.vacuum;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Handler;
import android.view.MotionEvent;
import android.view.View;
import ar.fran.bloody.Ui;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The house: rooms in soft colors, the chosen ones full and the rest faded, the base, the robot and its trail. */
final class MapView extends View {
    interface Tap { void room(String id); }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG), image = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Matrix fit = new Matrix();
    private final Handler main = new Handler(android.os.Looper.getMainLooper());
    private ExecutorService drawing;
    private MapData map;
    private MapData.Picture picture;
    private Bitmap bitmap;
    private Set<String> chosen = new HashSet<>();
    private int asked;
    private float scale = 1, left, top, downX, downY;
    Tap tap;

    MapView(Context c) {
        super(c);
        setContentDescription(c.getString(R.string.map_description));
    }

    void show(MapData m, Set<String> selected) {
        if (m == map && selected.equals(chosen) && picture != null) return;
        if (m != map) invalidate();
        // While it cleans only the robot moves: the rooms are not painted again for that.
        boolean same = picture != null && map != null && m.sameRooms(map) && selected.equals(chosen);
        map = m;
        if (same) return;
        chosen = new HashSet<>(selected);
        draw();
    }

    /** The picture is made off the screen's thread; only the latest one asked for is kept. */
    private void draw() {
        MapData m = map;
        if (m == null) return;
        int[] colors = colors();
        int mine = ++asked;
        if (drawing == null) drawing = Executors.newSingleThreadExecutor();
        drawing.execute(() -> {
            MapData.Picture p = m.picture(colors);
            if (p == null) return;
            Bitmap b = Bitmap.createBitmap(p.pixels, p.width * p.scale, p.height * p.scale, Bitmap.Config.ARGB_8888);
            main.post(() -> {
                if (mine != asked) return;
                boolean resized = picture == null || picture.width != p.width || picture.height != p.height;
                picture = p;
                p.pixels = null;
                bitmap = b;
                if (resized) requestLayout();
                invalidate();
            });
        });
    }

    void release() {
        if (drawing != null) drawing.shutdown();
        drawing = null;
        picture = null;
    }

    private int[] colors() {
        Context c = getContext();
        int[] room = {c.getColor(R.color.room0), c.getColor(R.color.room1), c.getColor(R.color.room2),
                c.getColor(R.color.room3), c.getColor(R.color.room4), c.getColor(R.color.room5)};
        int[] colors = new int[256];
        int back = c.getColor(R.color.card);
        for (int i = 1; i < 254; i++) {
            int color = room[i % room.length];
            boolean faded = !chosen.isEmpty() && !chosen.contains(String.valueOf(i));
            colors[i] = faded ? mix(color, back, 0.7f) : color;
        }
        colors[254] = c.getColor(R.color.floor);
        colors[255] = c.getColor(R.color.wall);
        return colors;
    }

    private static int mix(int a, int b, float t) {
        int out = 0xFF000000;
        for (int shift = 0; shift < 24; shift += 8) {
            out |= (int) (((a >> shift) & 255) * (1 - t) + ((b >> shift) & 255) * t) << shift;
        }
        return out;
    }

    @Override protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w), screen = getResources().getDisplayMetrics().heightPixels;
        int least = Ui.dp(getContext(), 200), most = Math.max(least, screen * 55 / 100);
        int height = picture == null ? least : Math.round(width * (float) picture.height / picture.width);
        height = Math.max(least, Math.min(most, height));
        if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY) height = MeasureSpec.getSize(h);
        setMeasuredDimension(width, height);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (bitmap == null || picture == null || map == null) return;
        Context c = getContext();
        float pad = Ui.dp(c, 16);
        scale = Math.max(0.01f, Math.min((getWidth() - 2 * pad) / picture.width, (getHeight() - 2 * pad) / picture.height));
        left = (getWidth() - picture.width * scale) / 2;
        top = (getHeight() - picture.height * scale) / 2;
        fit.setScale(scale / picture.scale, scale / picture.scale);
        fit.postTranslate(left, top);
        canvas.drawBitmap(bitmap, fit, image);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(Ui.dp(c, 1.5f));
        paint.setColor(c.getColor(R.color.path));
        Path trail = new Path();
        for (float[] run : map.path) {
            trail.moveTo(x(run[0]), y(run[1]));
            for (int i = 2; i + 1 < run.length; i += 2) trail.lineTo(x(run[i]), y(run[i + 1]));
        }
        canvas.drawPath(trail, paint);

        paint.setStyle(Paint.Style.FILL);
        paint.setTypeface(Ui.strong(c));
        paint.setTextSize(Ui.dp(c, 12));
        paint.setTextAlign(Paint.Align.CENTER);
        for (MapData.Label room : map.rooms) {
            if (room.x < 0 || room.name.isEmpty()) continue;
            boolean on = chosen.contains(room.id);
            String name = on ? "✓ " + room.name : room.name;
            float w = paint.measureText(name) / 2 + Ui.dp(c, 8), h = Ui.dp(c, 11);
            float cx = Math.max(w, Math.min(getWidth() - w, x(room.x))), cy = y(room.y);
            paint.setColor(c.getColor(on ? R.color.action : R.color.surface));
            paint.setAlpha(on ? 255 : 220);
            canvas.drawRoundRect(new RectF(cx - w, cy - h, cx + w, cy + h), h, h, paint);
            paint.setColor(c.getColor(on ? R.color.on_accent : R.color.text));
            canvas.drawText(name, cx, cy - (paint.ascent() + paint.descent()) / 2, paint);
        }
        if (map.dock != null) {
            float x = x(map.dock[0]), y = y(map.dock[1]), r = Ui.dp(c, 7);
            paint.setColor(c.getColor(R.color.ok));
            canvas.drawRoundRect(new RectF(x - r, y - r, x + r, y + r), r / 3, r / 3, paint);
            paint.setColor(c.getColor(R.color.card));
            canvas.drawCircle(x, y, r / 3, paint);
        }
        if (map.robot != null) {
            float x = x(map.robot[0]), y = y(map.robot[1]);
            paint.setColor(c.getColor(R.color.action));
            canvas.drawCircle(x, y, Ui.dp(c, 9), paint);
            paint.setColor(c.getColor(R.color.on_accent));
            canvas.drawCircle(x, y, Ui.dp(c, 3.5f), paint);
        }
    }

    private float x(float cell) {
        return left + (cell - picture.x) * scale;
    }

    private float y(float cell) {
        return top + (cell - picture.y) * scale;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (tap == null || picture == null || map == null) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downY = e.getY();
                return true;
            case MotionEvent.ACTION_UP:
                if (Math.hypot(e.getX() - downX, e.getY() - downY) > Ui.dp(getContext(), 12)) return true;
                int id = map.roomAt((e.getX() - left) / scale + picture.x, (e.getY() - top) / scale + picture.y,
                        Math.round(Ui.dp(getContext(), 16) / scale));
                if (id > 0) {
                    performClick();
                    tap.room(String.valueOf(id));
                }
                return true;
            default:
                return true;
        }
    }

    @Override public boolean performClick() {
        return super.performClick();
    }
}
