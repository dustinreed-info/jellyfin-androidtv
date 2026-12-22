package org.jellyfin.androidtv.ui.playback;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.ImageFormat;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.DataSpace;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;
import androidx.media3.common.Player;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import info.dustinreed.ambilight.IPlayerZones;
import timber.log.Timber;

/**
 * Lets the Ambilight app follow HDR films, which Android hides from screen sharing on Amlogic players.
 * The decoder hands its pictures to this class. Each one is shown unchanged and a few rows of the
 * reduced copy inside the same buffer become the light colors, so there is no second stream.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
final class FilmLights implements ServiceConnection, SurfaceHolder.Callback, AutoCloseable {
    private static final String LIGHTS_APP = "info.dustinreed.ambilight";
    private static final int MAX_IMAGES = 8;
    /** Transactions reach the screen at the next refresh, so hand a picture over slightly early. */
    private static final long LEAD_MS = 10;
    private static final long REPEAT_MS = 150;
    private static final long REPORT_MS = 10_000;

    private static native int copyRows(HardwareBuffer buffer, int[] offsets, int length, byte[] out);

    private final Context context;
    private final Player player;
    private final SurfaceView view;
    private final HandlerThread showThread = new HandlerThread("FilmLightsShow", android.os.Process.THREAD_PRIORITY_DISPLAY);
    private final HandlerThread readThread = new HandlerThread("FilmLightsRead");
    private final Handler show;
    private final Handler read;
    private final AtomicBoolean reading = new AtomicBoolean();
    private final int[] colors = new int[HdrZones.COUNT];
    private volatile IPlayerZones output;
    private volatile ImageReader reader;
    private HdrZones zones;
    private byte[] rows;
    private int filmWidth, filmHeight;
    private boolean filled;
    private long sentAt, reportAt, readTotal;
    private int shown, late, sent, refused, failed, reads;

    // Used on the show thread only.
    private SurfaceControl layer;
    private Rect source;
    private int viewWidth, viewHeight;

    /** Returns null on devices where the picture cannot be read or the lights app is missing. */
    static FilmLights create(Context context, Player player, SurfaceView view) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || view == null) return null;
        if (context.getPackageManager().resolveService(service(), 0) == null || !hasAmlogicDecoder()) return null;
        try {
            System.loadLibrary("film_lights");
            return new FilmLights(context, player, view);
        } catch (UnsatisfiedLinkError error) {
            Timber.w(error, "Film lights are unavailable");
            return null;
        }
    }

    private static Intent service() {
        return new Intent().setClassName(LIGHTS_APP, LIGHTS_APP + ".PlayerZoneService");
    }

    private static boolean hasAmlogicDecoder() {
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (info.getName().equals("c2.amlogic.hevc.decoder")) return true;
        }
        return false;
    }

    private FilmLights(Context context, Player player, SurfaceView view) {
        this.context = context.getApplicationContext();
        this.player = player;
        this.view = view;
        showThread.start();
        readThread.start();
        show = new Handler(showThread.getLooper());
        read = new Handler(readThread.getLooper());
    }

    /** Takes over the picture for a 4K HDR film and gives it back to the normal surface for everything else. */
    void prepare(boolean hdr, int width, int height) {
        if (hdr && width > 1920) start(width, height);
        else stop();
    }

    private void start(int width, int height) {
        if (reader != null && width == filmWidth && height == filmHeight) return;
        stop();
        try {
            if (!context.bindService(service(), this, Context.BIND_AUTO_CREATE)) {
                context.unbindService(this);
                return;
            }
        } catch (SecurityException error) {
            Timber.w("The lights app does not trust this app");
            return;
        }
        filmWidth = width;
        filmHeight = height;
        ImageReader next = ImageReader.newInstance(width, height, ImageFormat.PRIVATE, MAX_IMAGES,
                HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE | HardwareBuffer.USAGE_COMPOSER_OVERLAY);
        next.setOnImageAvailableListener(this::receive, show);
        reader = next;
        read.post(() -> {
            zones = new HdrZones(width, height);
            rows = new byte[zones.byteCount()];
            filled = false;
        });
        view.getHolder().addCallback(this);
        if (view.getHolder().getSurface().isValid()) attach(view.getWidth(), view.getHeight());
        player.setVideoSurface(next.getSurface());
        read.postDelayed(this::repeat, REPEAT_MS);
        Timber.i("Film lights on for %dx%d", width, height);
    }

    private void stop() {
        ImageReader old = reader;
        if (old == null) return;
        reader = null;
        view.getHolder().removeCallback(this);
        player.setVideoSurfaceView(view);
        context.unbindService(this);
        output = null;
        show.post(() -> {
            detach();
            old.close();
        });
        read.post(this::report);
    }

    @Override
    public void onServiceConnected(ComponentName name, IBinder binder) {
        if (reader != null) output = IPlayerZones.Stub.asInterface(binder);
    }

    @Override
    public void onServiceDisconnected(ComponentName name) {
        output = null;
    }

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
        attach(width, height);
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        show.post(this::detach);
    }

    private void attach(int width, int height) {
        SurfaceControl parent = view.getSurfaceControl();
        show.post(() -> {
            if (reader == null || !parent.isValid()) return;
            viewWidth = width;
            viewHeight = height;
            try (SurfaceControl.Transaction change = new SurfaceControl.Transaction()) {
                if (layer == null) layer = new SurfaceControl.Builder().setName("Film").setFormat(PixelFormat.OPAQUE).setParent(parent).build();
                else change.reparent(layer, parent);
                if (source != null) change.setGeometry(layer, source, new Rect(0, 0, width, height), Surface.ROTATION_0);
                change.setLayer(layer, 1).setVisibility(layer, true).apply();
            }
        });
    }

    private void detach() {
        if (layer == null) return;
        try (SurfaceControl.Transaction change = new SurfaceControl.Transaction()) {
            change.reparent(layer, null).apply();
        }
        layer.release();
        layer = null;
        source = null;
    }

    /** Holds a picture until the moment the player chose for it. */
    private void receive(ImageReader from) {
        Image image;
        try {
            image = from.acquireNextImage();
        } catch (IllegalStateException error) {
            late++;
            return;
        }
        if (image == null) return;
        long wait = (image.getTimestamp() - System.nanoTime()) / 1_000_000 - LEAD_MS;
        if (wait > 0 && wait < 1000) show.postDelayed(() -> present(from, image), wait);
        else {
            if (wait < -50) late++;
            present(from, image);
        }
    }

    private void present(ImageReader from, Image image) {
        HardwareBuffer buffer = from == reader && layer != null ? image.getHardwareBuffer() : null;
        if (buffer == null) {
            image.close();
            return;
        }
        // The screen and the color reader both need the buffer. The last one gives it back to the decoder.
        AtomicInteger users = new AtomicInteger(2);
        Runnable done = () -> {
            if (users.decrementAndGet() > 0) return;
            buffer.close();
            image.close();
        };
        if (source == null) source = new Rect(0, 0, filmWidth, filmHeight);
        try (SurfaceControl.Transaction change = new SurfaceControl.Transaction()) {
            change.setBuffer(layer, buffer, null, fence -> {
                fence.awaitForever();
                fence.close();
                done.run();
            });
            change.setDataSpace(layer, image.getDataSpace());
            change.setGeometry(layer, source, new Rect(0, 0, viewWidth, viewHeight), Surface.ROTATION_0);
            change.apply();
        }
        shown++;
        boolean readable = DataSpace.getTransfer(image.getDataSpace()) == DataSpace.TRANSFER_ST2084 && buffer.getWidth() > 1920;
        if (!readable || !reading.compareAndSet(false, true) || !read.post(() -> {
            try {
                colors(buffer);
            } finally {
                reading.set(false);
                done.run();
            }
        })) done.run();
    }

    private void colors(HardwareBuffer buffer) {
        if (zones == null) return;
        long start = System.nanoTime();
        int size = copyRows(buffer, zones.offsets, zones.rowLength(), rows);
        if (size < 0) {
            if (failed++ == 0) Timber.w("Reading film colors failed with %d", size);
            return;
        }
        zones.reduce(rows, colors);
        if (reads++ == 0) Timber.i("First film colors, picture memory %d bytes", size);
        readTotal += System.nanoTime() - start;
        filled = true;
        send();
        if (SystemClock.elapsedRealtime() - reportAt > REPORT_MS) report();
    }

    /** Keeps the lights on while the film is paused. */
    private void repeat() {
        if (reader == null) return;
        if (filled && SystemClock.elapsedRealtime() - sentAt >= REPEAT_MS) send();
        read.postDelayed(this::repeat, REPEAT_MS);
    }

    private void send() {
        IPlayerZones target = output;
        sentAt = SystemClock.elapsedRealtime();
        try {
            if (target != null && target.submit(SystemClock.elapsedRealtimeNanos(), colors)) sent++;
            else refused++;
        } catch (RemoteException error) {
            refused++;
        }
    }

    private void report() {
        reportAt = SystemClock.elapsedRealtime();
        Timber.i("Film lights: %d pictures shown, %d late, %d color grids sent, %d refused, %d failed, %.1f ms per reading",
                shown, late, sent, refused, failed, reads == 0 ? 0 : readTotal / 1e6 / reads);
    }

    @Override
    public void close() {
        stop();
        show.post(showThread::quitSafely);
        read.post(readThread::quitSafely);
    }
}
