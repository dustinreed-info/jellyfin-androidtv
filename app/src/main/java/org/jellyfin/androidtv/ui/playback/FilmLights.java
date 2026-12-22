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
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;
import androidx.media3.common.Player;

import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import info.dustinreed.ambilight.IPlayerZones;
import timber.log.Timber;

/**
 * Lets the Ambilight app follow HEVC, VP9 and AV1 films, which Amlogic players hide from screen sharing.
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
    private static final long WATCH_MS = 1000;
    private static final long STUCK_MS = 2500;
    private static final int MAX_RENEWALS = 3;
    /** Jellyfin's names for the formats whose pictures screen sharing cannot see. */
    private static final Set<String> HIDDEN_CODECS = Set.of("hevc", "vp9", "av1");

    /**
     * Amlogic decoders still report the old values, which are not in {@link DataSpace}.
     * https://android.googlesource.com/platform/system/core/+/refs/heads/main/libsystem/include/system/graphics-base-v1.0.h
     */
    private static final int LEGACY_BT601_625 = 0x102;
    private static final int LEGACY_BT601_525 = 0x103;

    private static native int copyRows(HardwareBuffer buffer, int[] offsets, int length, byte[] out);

    private final Context context;
    private final Player player;
    private final SurfaceView view;
    private final HandlerThread showThread = new HandlerThread("FilmLightsShow", android.os.Process.THREAD_PRIORITY_DISPLAY);
    private final HandlerThread readThread = new HandlerThread("FilmLightsRead");
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Handler show;
    private final Handler read;
    private final AtomicBoolean reading = new AtomicBoolean();
    private final int[] colors = new int[FilmZones.COUNT];
    private volatile IPlayerZones output;
    private volatile ImageReader reader;
    private volatile boolean starved;
    private volatile long arrivedAt;
    private int renewals;
    private boolean bound;
    private FilmZones zones;
    private int zonesWidth, zonesHeight;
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

    /** Takes over the picture of a film that screen sharing cannot see and gives it back to the normal surface for everything else. */
    void prepare(String codec, int width, int height) {
        if (codec != null && HIDDEN_CODECS.contains(codec) && FilmZones.fits(width, height)) start(width, height);
        else stop();
    }

    private void start(int width, int height) {
        if (reader != null && width == filmWidth && height == filmHeight) return;
        stop();
        bind();
        if (!bound) return;
        filmWidth = width;
        filmHeight = height;
        renewals = 0;
        ImageReader next = open();
        read.post(() -> {
            zones = null;
            filled = false;
        });
        view.getHolder().addCallback(this);
        if (view.getHolder().getSurface().isValid()) attach(view.getWidth(), view.getHeight());
        player.setVideoSurface(next.getSurface());
        read.postDelayed(this::repeat, REPEAT_MS);
        main.postDelayed(this::watch, WATCH_MS);
        Timber.i("Film lights on for %dx%d", width, height);
    }

    private void bind() {
        try {
            bound = context.bindService(service(), this, Context.BIND_AUTO_CREATE);
            if (!bound) context.unbindService(this);
        } catch (SecurityException error) {
            Timber.w("The lights app does not trust this app");
        }
    }

    private void unbind() {
        if (bound) context.unbindService(this);
        bound = false;
        output = null;
    }

    private ImageReader open() {
        ImageReader next = ImageReader.newInstance(filmWidth, filmHeight, ImageFormat.PRIVATE, MAX_IMAGES,
                HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE | HardwareBuffer.USAGE_COMPOSER_OVERLAY);
        next.setOnImageAvailableListener(this::receive, show);
        starved = false;
        arrivedAt = SystemClock.elapsedRealtime();
        reader = next;
        return next;
    }

    /**
     * The player's clock follows the sound, so it does not notice when the screen stops giving pictures back.
     * No new pictures with free slots is normal, for example when the sound of a film is longer.
     */
    private void watch() {
        if (reader == null) return;
        if (!bound) bind();
        long now = SystemClock.elapsedRealtime();
        if (!player.isPlaying() || !starved) arrivedAt = now;
        else if (now - arrivedAt > STUCK_MS) renew();
        if (reader != null) main.postDelayed(this::watch, WATCH_MS);
    }

    /** Restarts the decoder at the same position with new buffers. A film that keeps getting stuck goes on without lights. */
    private void renew() {
        ImageReader old = reader;
        // Only a new decoder is sure to have free buffers. It also has to leave the old surface before that is closed.
        player.stop();
        if (++renewals > MAX_RENEWALS) {
            Timber.w("The picture keeps getting stuck, showing the film without lights");
            stop();
        } else {
            Timber.w("The picture was stuck, starting it again");
            player.setVideoSurface(open().getSurface());
            show.post(() -> {
                detach();
                old.close();
            });
            if (view.getHolder().getSurface().isValid()) attach(view.getWidth(), view.getHeight());
        }
        player.prepare();
    }

    private void stop() {
        ImageReader old = reader;
        if (old == null) return;
        reader = null;
        main.removeCallbacksAndMessages(null);
        view.getHolder().removeCallback(this);
        player.setVideoSurfaceView(view);
        unbind();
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

    /** Android does not connect again after an update of the lights app. The next watch does. */
    @Override
    public void onBindingDied(ComponentName name) {
        unbind();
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

    private void receive(ImageReader from) {
        while (from == reader) {
            Image image = acquire(from);
            if (image == null) return;
            arrivedAt = SystemClock.elapsedRealtime();
            schedule(from, image);
        }
    }

    /** Returns null when nothing is waiting or all pictures are in use. The next one given back then calls receive again. */
    private Image acquire(ImageReader from) {
        try {
            return from.acquireNextImage();
        } catch (IllegalStateException full) {
            starved = true;
        }
        try {
            // One may have come back before the flag was set.
            Image image = from.acquireNextImage();
            starved = false;
            return image;
        } catch (IllegalStateException full) {
            return null;
        }
    }

    /** Takes the pictures that had to wait, because the reader does not announce them a second time. */
    private void resume(ImageReader from) {
        if (starved && from == reader) show.post(() -> {
            starved = false;
            receive(from);
        });
    }

    /** Holds a picture until the moment the player chose for it. */
    private void schedule(ImageReader from, Image image) {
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
            resume(from);
            return;
        }
        // The screen and the color reader both need the buffer. The last one gives it back to the decoder.
        AtomicInteger users = new AtomicInteger(2);
        Runnable done = () -> {
            if (users.decrementAndGet() > 0) return;
            buffer.close();
            image.close();
            resume(from);
        };
        // The buffers are larger than the picture, and the server may send a smaller picture than the original file.
        source = image.getCropRect();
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
        int width = source.width(), height = source.height();
        FilmZones.Colors film = colors(image.getDataSpace());
        if (!FilmZones.fits(width, height) || !reading.compareAndSet(false, true) || !read.post(() -> {
            try {
                colors(buffer, width, height, film);
            } finally {
                reading.set(false);
                done.run();
            }
        })) done.run();
    }

    private static FilmZones.Colors colors(int space) {
        if (DataSpace.getTransfer(space) == DataSpace.TRANSFER_ST2084) return FilmZones.Colors.PQ;
        int standard = DataSpace.getStandard(space);
        if (standard == DataSpace.STANDARD_BT2020) return FilmZones.Colors.BT2020;
        boolean old = space == LEGACY_BT601_625 || space == LEGACY_BT601_525
                || standard == DataSpace.STANDARD_BT601_625 || standard == DataSpace.STANDARD_BT601_525;
        return old ? FilmZones.Colors.BT601 : FilmZones.Colors.BT709;
    }

    private void colors(HardwareBuffer buffer, int width, int height, FilmZones.Colors film) {
        if (reader == null) return;
        long start = System.nanoTime();
        if (zones == null || zonesWidth != width || zonesHeight != height) {
            zones = new FilmZones(width, height);
            rows = new byte[zones.byteCount()];
            zonesWidth = width;
            zonesHeight = height;
        }
        int size = copyRows(buffer, zones.offsets, zones.rowLength(), rows);
        // H.264 from a converting server is stored in full size. Screen sharing can see that.
        if (size != buffer.getWidth() * buffer.getHeight() * 3 / 32) {
            if (failed++ == 0) Timber.w("Reading film colors failed with %d", size);
            return;
        }
        zones.reduce(rows, film, colors);
        if (reads++ == 0) Timber.i("First film colors, %dx%d %s, picture memory %d bytes", width, height, film, size);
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
