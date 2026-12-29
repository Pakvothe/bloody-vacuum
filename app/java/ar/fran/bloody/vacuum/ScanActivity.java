package ar.fran.bloody.vacuum;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.hardware.display.DisplayManager;
import android.media.Image;
import android.media.ImageReader;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.Settings;
import android.util.Size;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import ar.fran.bloody.BloodyActivity;
import ar.fran.bloody.NativeCore;
import ar.fran.bloody.Ui;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The camera, looking for the server's QR code. It answers with the link's text; pairing still needs the
 * confirmation on the pairing page. Frames stay in memory: the newest one is decoded and overwritten.
 *
 * The camera is only open between onResume and onPause. Everything here runs on the main thread, except
 * the decoding, on one thread of its own.
 */
public final class ScanActivity extends BloodyActivity implements TextureView.SurfaceTextureListener,
        DisplayManager.DisplayListener {
    static final String LINK = "link";
    private static final int PERMISSION = 1;

    private final Handler main = new Handler(Looper.getMainLooper());
    private HandlerThread thread;
    private Handler decoder;

    private View viewfinder;
    private TextureView preview;
    private TextView message;
    private TextView action;

    private boolean resumed, asked, answered;
    /** What is open now; a callback of an earlier opening finds another number here. */
    private int generation;
    private boolean opening;
    private CameraDevice camera;
    private CameraCaptureSession capture;
    private ImageReader reader;
    private Surface surface;
    private Size size;
    private int sensor;

    /** The square cut from the frame, given to the decoder while {@code busy}. */
    private byte[] frame;
    private volatile boolean busy;

    private final Runnable hint = () -> say(R.string.scan_hint, 0, null);

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null) {
            asked = saved.getBoolean("asked");
            answered = saved.getBoolean("answered");
        }
        thread = new HandlerThread("scan");
        thread.start();
        decoder = new Handler(thread.getLooper());
        build();
        if (!granted() && !asked) {
            asked = true;
            requestPermissions(new String[]{Manifest.permission.CAMERA}, PERMISSION);
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("asked", asked);
        out.putBoolean("answered", answered);
    }

    private void build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.addView(Ui.bar(this, getString(R.string.scan_title), v -> finish()));

        preview = new TextureView(this);
        preview.setSurfaceTextureListener(this);
        preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        // The largest square that fits.
        FrameLayout square = new FrameLayout(this) {
            @Override protected void onMeasure(int w, int h) {
                super.onMeasure(w, h);
                int side = Math.max(0, Math.min(getMeasuredWidth() - getPaddingLeft() - getPaddingRight(),
                        getMeasuredHeight() - getPaddingTop() - getPaddingBottom()));
                int exact = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY);
                preview.measure(exact, exact);
            }
        };
        square.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        square.addView(preview, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        viewfinder = square;

        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 16));
        message = Ui.body(this, getString(R.string.scan_hint));
        message.setGravity(Gravity.CENTER_HORIZONTAL);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        words.addView(message);
        action = Ui.secondary(this, "", null);
        action.setVisibility(View.GONE);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = Ui.dp(this, 16);
        words.addView(action, p);
        // Large text on a small screen scrolls.
        ScrollView scroll = new ScrollView(this);
        scroll.addView(words);

        Configuration c = getResources().getConfiguration();
        boolean wide = c.screenWidthDp > c.screenHeightDp;
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        content.addView(square, new LinearLayout.LayoutParams(wide ? 0 : -1, wide ? -1 : 0, wide ? 1 : 3));
        content.addView(scroll, new LinearLayout.LayoutParams(wide ? 0 : -1, wide ? -1 : 0, wide ? 1 : 2));
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        setScreen(root);
    }

    private void say(int text, int button, Runnable then) {
        String s = getString(text);
        // Setting the same text again would be read out again.
        if (!s.contentEquals(message.getText())) message.setText(s);
        // With no picture to show, the words get the whole screen.
        viewfinder.setVisibility(text == R.string.scan_hint || text == R.string.scan_not_ours ? View.VISIBLE : View.GONE);
        if (button == 0) {
            action.setVisibility(View.GONE);
        } else {
            action.setText(button);
            action.setOnClickListener(v -> then.run());
            action.setVisibility(View.VISIBLE);
        }
    }

    private boolean granted() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (code != PERMISSION) return;
        answered = true;
        if (resumed) start();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        getSystemService(DisplayManager.class).registerDisplayListener(this, main);
        start();
    }

    @Override protected void onPause() {
        resumed = false;
        getSystemService(DisplayManager.class).unregisterDisplayListener(this);
        stop();
        super.onPause();
    }

    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        thread.quit();
        super.onDestroy();
    }

    /** Opens the camera when everything it needs is there; otherwise says what is missing. */
    private void start() {
        if (!resumed || isFinishing() || opening || camera != null) return;
        if (!granted()) {
            if (answered) say(R.string.scan_denied, R.string.scan_settings, this::openSettings);
            return;
        }
        say(R.string.scan_hint, 0, null);
        if (!preview.isAvailable()) return;
        CameraManager manager = getSystemService(CameraManager.class);
        try {
            String id = null;
            CameraCharacteristics chosen = null;
            for (String each : manager.getCameraIdList()) {
                CameraCharacteristics c = manager.getCameraCharacteristics(each);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                boolean back = facing != null && facing == CameraCharacteristics.LENS_FACING_BACK;
                if (id == null || back) {
                    id = each;
                    chosen = c;
                }
                if (back) break;
            }
            size = id == null ? null : pick(chosen);
            if (size == null) {
                say(R.string.scan_no_camera, 0, null);
                return;
            }
            Integer orientation = chosen.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensor = orientation == null ? 90 : orientation;
            int[] modes = chosen.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
            boolean focus = false;
            if (modes != null) for (int m : modes) focus |= m == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE;
            transform();
            opening = true;
            manager.openCamera(id, opened(generation, focus), main);
        } catch (CameraAccessException | SecurityException | IllegalArgumentException e) {
            failed();
        }
    }

    /** A frame size for both the picture and the decoder, near 1280x720. */
    private static Size pick(CameraCharacteristics c) {
        StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map == null) return null;
        Size[] frames = map.getOutputSizes(ImageFormat.YUV_420_888), shown = map.getOutputSizes(SurfaceTexture.class);
        if (frames == null || shown == null) return null;
        List<Size> both = Arrays.asList(shown);
        Size best = null;
        long bestScore = Long.MAX_VALUE;
        for (Size s : frames) {
            long pixels = (long) s.getWidth() * s.getHeight();
            int side = Math.min(s.getWidth(), s.getHeight());
            // The core takes no more.
            if (!both.contains(s) || pixels > 2_100_000 || side < 240) continue;
            long score = Math.abs(side - 720) * 10_000L + Math.abs(pixels - 1280 * 720) / 1000;
            if (score < bestScore) {
                best = s;
                bestScore = score;
            }
        }
        return best;
    }

    private CameraDevice.StateCallback opened(int mine, boolean focus) {
        return new CameraDevice.StateCallback() {
            @Override public void onOpened(CameraDevice device) {
                if (mine != generation) {
                    device.close();
                    return;
                }
                opening = false;
                camera = device;
                session(mine, focus);
            }

            @Override public void onDisconnected(CameraDevice device) {
                device.close();
                if (mine == generation) failed();
            }

            @Override public void onError(CameraDevice device, int error) {
                device.close();
                if (mine == generation) failed();
            }
        };
    }

    private void session(int mine, boolean focus) {
        try {
            SurfaceTexture texture = preview.getSurfaceTexture();
            if (texture == null) {
                stop();
                return;
            }
            texture.setDefaultBufferSize(size.getWidth(), size.getHeight());
            surface = new Surface(texture);
            reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 2);
            reader.setOnImageAvailableListener(r -> take(r, mine), main);
            CaptureRequest.Builder request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            request.addTarget(surface);
            request.addTarget(reader.getSurface());
            if (focus) request.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            camera.createCaptureSession(Arrays.asList(surface, reader.getSurface()), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession s) {
                    if (mine != generation) return;
                    capture = s;
                    try {
                        s.setRepeatingRequest(request.build(), null, main);
                    } catch (CameraAccessException | IllegalStateException e) {
                        failed();
                    }
                }

                @Override public void onConfigureFailed(CameraCaptureSession s) {
                    if (mine == generation) failed();
                }
            }, main);
        } catch (CameraAccessException | IllegalStateException | IllegalArgumentException e) {
            failed();
        }
    }

    private void stop() {
        generation++;
        opening = false;
        main.removeCallbacks(hint);
        if (capture != null) capture.close();
        capture = null;
        if (camera != null) camera.close();
        camera = null;
        if (reader != null) reader.close();
        reader = null;
        if (surface != null) surface.release();
        surface = null;
    }

    private void failed() {
        stop();
        say(R.string.scan_failed, R.string.scan_retry, this::start);
    }

    /** The newest frame: its middle square goes to the decoder, unless that one is still working. */
    private void take(ImageReader from, int mine) {
        if (mine != generation) return;
        int side, length;
        try (Image image = from.acquireLatestImage()) {
            if (image == null || busy) return;
            Image.Plane luma = image.getPlanes()[0];
            ByteBuffer pixels = luma.getBuffer();
            int row = luma.getRowStride(), step = luma.getPixelStride();
            side = Math.min(image.getWidth(), image.getHeight());
            int left = (image.getWidth() - side) / 2, top = (image.getHeight() - side) / 2;
            length = 4 + side * side;
            if (frame == null || frame.length != length) frame = new byte[length];
            for (int y = 0; y < side; y++) {
                int start = (top + y) * row + left * step;
                if (step == 1) {
                    pixels.position(start);
                    pixels.get(frame, 4 + y * side, side);
                } else {
                    for (int x = 0; x < side; x++) frame[4 + y * side + x] = pixels.get(start + x * step);
                }
            }
        } catch (IllegalStateException | IllegalArgumentException | java.nio.BufferUnderflowException e) {
            return;
        }
        // The request of op 14: width, height, then the luma.
        frame[0] = frame[2] = (byte) side;
        frame[1] = frame[3] = (byte) (side >> 8);
        busy = true;
        byte[] request = frame;
        decoder.post(() -> {
            byte[] out = new byte[8192];
            int n = NativeCore.call(Core.QR, request, out);
            String text = n > 0 ? new String(out, 0, n, StandardCharsets.UTF_8) : null;
            boolean ours = text != null && Core.run(Core.PAIR_LINK, text) != null;
            busy = false;
            if (text != null) main.post(() -> found(mine, text, ours));
        });
    }

    private void found(int mine, String text, boolean ours) {
        if (mine != generation) return;
        if (!ours) {
            main.removeCallbacks(hint);
            say(R.string.scan_not_ours, 0, null);
            main.postDelayed(hint, 3000);
            return;
        }
        stop();
        setResult(RESULT_OK, new Intent().putExtra(LINK, text));
        finish();
    }

    private void openSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null)));
        } catch (android.content.ActivityNotFoundException ignored) { /* the text says where to go */ }
    }

    /** The middle square of the frame, upright, on the square view. */
    private void transform() {
        if (size == null || preview.getWidth() == 0) return;
        // As the view receives it, upright for the device's natural position.
        boolean turned = sensor % 180 != 0;
        float w = turned ? size.getHeight() : size.getWidth(), h = turned ? size.getWidth() : size.getHeight();
        float c = preview.getWidth() / 2f;
        Matrix m = new Matrix();
        m.setScale(Math.max(1, w / h), Math.max(1, h / w), c, c);
        m.postRotate(-90 * preview.getDisplay().getRotation(), c, c);
        preview.setTransform(m);
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) {
        start();
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) {
        transform();
    }

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s) {
        stop();
        return true;
    }

    @Override public void onSurfaceTextureUpdated(SurfaceTexture s) {}

    @Override public void onDisplayAdded(int id) {}

    @Override public void onDisplayRemoved(int id) {}

    /** Turning the phone upside down changes no configuration. */
    @Override public void onDisplayChanged(int id) {
        if (preview.getDisplay() != null) transform();
    }
}
