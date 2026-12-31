package ee.forgr.capacitor.twilio.video;

import android.graphics.Matrix;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.Surface;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.capgo.nativesurface.core.NativeSurfaceConfig;
import app.capgo.nativesurface.core.NativeSurfaceProducer;
import app.capgo.nativesurface.core.SurfaceInputEvent;
import com.twilio.video.VideoTrack;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;
import tvi.webrtc.EglBase;
import tvi.webrtc.GlRectDrawer;
import tvi.webrtc.VideoFrame;
import tvi.webrtc.VideoFrameDrawer;
import tvi.webrtc.VideoSink;

/**
 * Mode A GPU-to-Canvas producer ({@code twilio-video}) for {@code @capgo/capacitor-native-surface}.
 * Receives frames from Twilio's {@link VideoTrack} via a per-attachment {@link VideoSink} and draws them directly
 * into the hardware MediaCodec input {@link Surface} using WebRTC's EGL/OpenGL ES pipeline.
 */
public class TwilioVideoSurfaceProducer implements NativeSurfaceProducer {

    private static final String TAG = "TwilioVideoSurface";
    private static final String PRODUCER_TYPE = "twilio-video";

    /**
     * One sink per attachment. Twilio frames do not name their track, so this identity is what tells
     * a late frame of a previous track apart from a frame of the current one.
     */
    private final class TrackAttachment implements VideoSink {

        @NonNull
        final VideoTrack track;

        TrackAttachment(@NonNull VideoTrack track) {
            this.track = track;
        }

        @Override
        public void onFrame(@NonNull VideoFrame frame) {
            enqueueFrame(frame, this);
        }
    }

    private static final class PendingFrame {

        @NonNull
        final VideoFrame frame;

        @NonNull
        final TrackAttachment source;

        PendingFrame(@NonNull VideoFrame frame, @NonNull TrackAttachment source) {
            this.frame = frame;
            this.source = source;
        }
    }

    private final Object stateLock = new Object();

    // Serializes sink registration so a concurrent stop() or track change can never leave this producer
    // registered on a stale track. Always taken before stateLock, and never taken from a frame callback.
    private final Object attachLock = new Object();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean renderScheduled = new AtomicBoolean(false);
    private final AtomicReference<PendingFrame> pendingFrame = new AtomicReference<>(null);

    @Nullable
    private volatile Function0<Unit> onFrameSubmitted;

    @Nullable
    private TrackAttachment attachment;

    @Nullable
    private String bridgeObserverId;

    @NonNull
    private String trackType = "remote";

    @Nullable
    private String participantSid;

    @NonNull
    private String resizeMode = "cover";

    // Null means "use the default for the current track type".
    @Nullable
    private Boolean mirrorOverride;

    // Upright size of the last frame of the current attachment, 0 until one is drawn. Guarded by stateLock.
    private int lastVideoWidth = 0;
    private int lastVideoHeight = 0;

    @Nullable
    private HandlerThread eglThread;

    @Nullable
    private Handler eglHandler;

    @Nullable
    private TwilioVideoDetachedClear detachedClear;

    @Nullable
    private EglBase eglBase;

    @Nullable
    private GlRectDrawer glDrawer;

    @Nullable
    private VideoFrameDrawer frameDrawer;

    @Nullable
    private Matrix drawMatrix;

    @NonNull
    @Override
    public String getProducerType() {
        return PRODUCER_TYPE;
    }

    @Override
    public void start(@NonNull NativeSurfaceConfig config, @NonNull Surface inputSurface, @NonNull Function0<Unit> onFrameSubmitted) {
        stop();

        Map<String, String> options = config.getOptions();
        String resolvedType = TwilioVideoSurfaceBridge.normalizeTrackType(options.get("trackType"));
        String resolvedSid = TwilioVideoSurfaceBridge.normalizeParticipantSid(options.get("participantSid"));
        String resolvedResize = TwilioVideoSurfaceOptions.normalizeResizeMode(
            options.get("resizeMode") != null ? options.get("resizeMode") : options.get("scaleType")
        );
        Boolean resolvedMirror = TwilioVideoSurfaceOptions.parseMirrorOverride(options.get("mirror"));

        HandlerThread thread = new HandlerThread("TwilioVideoSurfaceEGL-" + config.getSurfaceId());
        thread.start();
        Handler handler = new Handler(thread.getLooper());

        synchronized (stateLock) {
            this.trackType = resolvedType;
            this.participantSid = resolvedSid;
            this.resizeMode = resolvedResize;
            this.mirrorOverride = resolvedMirror;
            this.onFrameSubmitted = onFrameSubmitted;
            this.eglThread = thread;
            this.eglHandler = handler;
            this.detachedClear = createDetachedClear(handler);
        }

        running.set(true);

        handler.post(() -> initEgl(inputSurface));

        String observerId = TwilioVideoSurfaceBridge.getInstance().addObserver(this::reattachTrack);
        synchronized (stateLock) {
            if (!running.get()) {
                TwilioVideoSurfaceBridge.getInstance().removeObserver(observerId);
                return;
            }
            this.bridgeObserverId = observerId;
        }

        reattachTrack();
    }

    @Override
    public void stop() {
        running.set(false);
        renderScheduled.set(false);

        String observerId;
        HandlerThread thread;
        Handler handler;

        synchronized (stateLock) {
            observerId = bridgeObserverId;
            bridgeObserverId = null;
            onFrameSubmitted = null;
            thread = eglThread;
            eglThread = null;
            handler = eglHandler;
            eglHandler = null;
            detachedClear = null;
        }

        TwilioVideoSurfaceBridge.getInstance().removeObserver(observerId);
        synchronized (attachLock) {
            // Waits for an in-flight reattachTrack(), then detaches whatever it attached.
            replaceAttachment(null);
        }

        PendingFrame leftover = pendingFrame.getAndSet(null);
        if (leftover != null) {
            leftover.frame.release();
        }

        if (handler != null && thread != null) {
            CountDownLatch released = new CountDownLatch(1);
            handler.post(() -> {
                releaseEgl();
                released.countDown();
            });
            try {
                released.await(500, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            thread.quitSafely();
        }
    }

    @Override
    public void handleInput(@NonNull SurfaceInputEvent event) {
        // Live Twilio video tracks do not consume canvas pointer input.
    }

    @Nullable
    @Override
    public Map<String, Object> handleCommand(@NonNull String command, @NonNull Map<String, String> payload) {
        if ("setTrack".equals(command) || "switchTrack".equals(command)) {
            synchronized (stateLock) {
                String requestedType = payload.get("trackType");
                if (requestedType != null && !requestedType.isEmpty()) {
                    trackType = TwilioVideoSurfaceBridge.normalizeTrackType(requestedType);
                }
                if (payload.containsKey("participantSid")) {
                    participantSid = TwilioVideoSurfaceBridge.normalizeParticipantSid(payload.get("participantSid"));
                }
                if (payload.containsKey("mirror")) {
                    mirrorOverride = TwilioVideoSurfaceOptions.parseMirrorOverride(payload.get("mirror"));
                }
                if (payload.containsKey("resizeMode")) {
                    resizeMode = TwilioVideoSurfaceOptions.normalizeResizeMode(payload.get("resizeMode"));
                }
            }
            reattachTrack();
            return buildStateMap();
        }

        if ("getState".equals(command)) {
            return buildStateMap();
        }

        if ("requestKeyFrame".equals(command)) {
            Map<String, Object> res = new HashMap<>();
            res.put("ok", true);
            return res;
        }

        return null;
    }

    private void enqueueFrame(@NonNull VideoFrame frame, @NonNull TrackAttachment source) {
        Handler handler;
        PendingFrame dropped;
        synchronized (stateLock) {
            handler = eglHandler;
            if (!running.get() || handler == null || attachment != source) {
                return;
            }
            frame.retain();
            dropped = pendingFrame.getAndSet(new PendingFrame(frame, source));
        }
        if (dropped != null) {
            dropped.frame.release();
        }

        if (renderScheduled.compareAndSet(false, true)) {
            handler.post(this::drainPendingFrame);
        }
    }

    private void initEgl(@NonNull Surface inputSurface) {
        if (!running.get() || !inputSurface.isValid()) {
            return;
        }
        try {
            EglBase base = EglBase.create(null, EglBase.CONFIG_RECORDABLE);
            // Owned right away, so releaseEgl() frees it when the surface becomes invalid during setup.
            eglBase = base;
            base.createSurface(inputSurface);
            base.makeCurrent();
            glDrawer = new GlRectDrawer();
            frameDrawer = new VideoFrameDrawer();
            drawMatrix = new Matrix();
        } catch (Throwable error) {
            Log.w(TAG, "Failed to initialize EGL surface for TwilioVideoSurfaceProducer", error);
            releaseEgl();
        }
    }

    private void releaseEgl() {
        if (frameDrawer != null) {
            try {
                frameDrawer.release();
            } catch (Throwable ignored) {
                // Ignore cleanup failure during teardown
            }
            frameDrawer = null;
        }
        if (glDrawer != null) {
            try {
                glDrawer.release();
            } catch (Throwable ignored) {
                // Ignore cleanup failure during teardown
            }
            glDrawer = null;
        }
        if (eglBase != null) {
            try {
                eglBase.releaseSurface();
            } catch (Throwable ignored) {
                // Ignore cleanup failure during teardown
            }
            try {
                eglBase.release();
            } catch (Throwable ignored) {
                // Ignore cleanup failure during teardown
            }
            eglBase = null;
        }
    }

    private void drainPendingFrame() {
        renderScheduled.set(false);
        PendingFrame pending = pendingFrame.getAndSet(null);
        if (pending == null) {
            return;
        }
        VideoFrame frame = pending.frame;

        VideoFrame i420Frame = null;
        try {
            if (
                !running.get() || eglBase == null || !eglBase.hasSurface() || glDrawer == null || frameDrawer == null || drawMatrix == null
            ) {
                return;
            }

            int surfaceWidth = eglBase.surfaceWidth();
            int surfaceHeight = eglBase.surfaceHeight();
            if (surfaceWidth <= 0 || surfaceHeight <= 0) {
                return;
            }

            VideoFrame.I420Buffer i420Buffer = frame.getBuffer().toI420();
            if (i420Buffer == null) {
                return;
            }
            i420Frame = new VideoFrame(i420Buffer, frame.getRotation(), frame.getTimestampNs());

            int frameWidth = i420Frame.getRotatedWidth();
            int frameHeight = i420Frame.getRotatedHeight();

            boolean shouldMirror;
            String currentResizeMode;
            synchronized (stateLock) {
                if (attachment != pending.source) {
                    // Late frame of a track that was detached or replaced.
                    return;
                }
                lastVideoWidth = frameWidth;
                lastVideoHeight = frameHeight;
                shouldMirror = TwilioVideoSurfaceOptions.resolveMirror(mirrorOverride, trackType);
                currentResizeMode = resizeMode;
            }

            updateDrawMatrix(frameWidth, frameHeight, surfaceWidth, surfaceHeight, shouldMirror, currentResizeMode);

            GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight);
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);

            // "contain" draws into a centered viewport so the cleared black background forms the bands.
            int[] viewport = TwilioVideoSurfaceOptions.RESIZE_CONTAIN.equals(currentResizeMode)
                ? TwilioVideoSurfaceOptions.fitCentered(frameWidth, frameHeight, surfaceWidth, surfaceHeight)
                : new int[] { 0, 0, surfaceWidth, surfaceHeight };
            frameDrawer.drawFrame(i420Frame, glDrawer, drawMatrix, viewport[0], viewport[1], viewport[2], viewport[3]);
            eglBase.swapBuffers();

            Function0<Unit> callback = onFrameSubmitted;
            if (callback != null) {
                callback.invoke();
            }
        } catch (Throwable error) {
            Log.w(TAG, "Error rendering Twilio video frame to NativeSurface", error);
        } finally {
            if (i420Frame != null) {
                i420Frame.release();
            }
            frame.release();
        }
    }

    /**
     * The canvas keeps its last picture until a new frame arrives, so clear it while no track is left.
     * Returns whether the clear should be repeated.
     */
    private boolean drawBlackIfDetached() {
        synchronized (stateLock) {
            if (attachment != null) {
                return false;
            }
        }
        if (!running.get() || eglBase == null || !eglBase.hasSurface()) {
            return false;
        }
        try {
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            eglBase.swapBuffers();

            Function0<Unit> callback = onFrameSubmitted;
            if (callback != null) {
                callback.invoke();
            }
            return true;
        } catch (Throwable error) {
            Log.w(TAG, "Error clearing the NativeSurface canvas", error);
            return false;
        }
    }

    @NonNull
    private TwilioVideoDetachedClear createDetachedClear(@NonNull Handler handler) {
        return new TwilioVideoDetachedClear(
            new TwilioVideoDetachedClear.Scheduler() {
                @Override
                public void postDelayed(@NonNull Runnable task, long delayMs) {
                    handler.postDelayed(task, delayMs);
                }

                @Override
                public void remove(@NonNull Runnable task) {
                    handler.removeCallbacks(task);
                }
            },
            this::drawBlackIfDetached
        );
    }

    private void updateDrawMatrix(
        int frameWidth,
        int frameHeight,
        int surfaceWidth,
        int surfaceHeight,
        boolean shouldMirror,
        @NonNull String currentResizeMode
    ) {
        Matrix matrix = drawMatrix;
        if (matrix == null) {
            return;
        }
        matrix.reset();
        matrix.preTranslate(0.5f, 0.5f);
        if (shouldMirror) {
            matrix.preScale(-1f, 1f);
        }

        // "contain" and "fill" show the whole frame, only "cover" (aspect fill) crops it.
        boolean cover = TwilioVideoSurfaceOptions.RESIZE_COVER.equals(currentResizeMode);
        if (cover && frameWidth > 0 && frameHeight > 0 && surfaceWidth > 0 && surfaceHeight > 0) {
            float frameAspect = (float) frameWidth / (float) frameHeight;
            float surfaceAspect = (float) surfaceWidth / (float) surfaceHeight;
            float scaleX = 1f;
            float scaleY = 1f;

            if (frameAspect > surfaceAspect) {
                scaleX = surfaceAspect / frameAspect;
            } else {
                scaleY = frameAspect / surfaceAspect;
            }

            matrix.preScale(scaleX, scaleY);
        }

        matrix.preTranslate(-0.5f, -0.5f);
    }

    private void reattachTrack() {
        synchronized (attachLock) {
            String targetType;
            String targetSid;
            TrackAttachment previous;

            synchronized (stateLock) {
                if (!running.get()) {
                    return;
                }
                targetType = trackType;
                targetSid = participantSid;
                previous = attachment;
            }

            VideoTrack nextTrack = TwilioVideoSurfaceBridge.getInstance().resolveTrack(targetType, targetSid);
            if ((previous != null ? previous.track : null) == nextTrack) {
                return;
            }

            TrackAttachment next = nextTrack != null ? new TrackAttachment(nextTrack) : null;
            replaceAttachment(next);
            if (next != null && !TwilioVideoSurfaceBridge.addSink(next.track, next)) {
                replaceAttachment(null);
                next = null;
            }
            if (next == null) {
                TwilioVideoDetachedClear clear;
                synchronized (stateLock) {
                    clear = detachedClear;
                }
                if (clear != null) {
                    // Queued behind frames already being drawn, so the old picture cannot come back.
                    clear.start();
                }
            }
        }
    }

    /**
     * Requires {@link #attachLock}. Frames of the previous attachment are ignored from here on.
     */
    private void replaceAttachment(@Nullable TrackAttachment next) {
        TrackAttachment previous;
        synchronized (stateLock) {
            previous = attachment;
            attachment = next;
            lastVideoWidth = 0;
            lastVideoHeight = 0;
        }
        if (previous != null) {
            TwilioVideoSurfaceBridge.removeSink(previous.track, previous);
        }
    }

    @NonNull
    private Map<String, Object> buildStateMap() {
        Map<String, Object> state = new HashMap<>();
        synchronized (stateLock) {
            state.put("trackType", trackType);
            state.put("participantSid", participantSid != null ? participantSid : "");
            state.put("attached", attachment != null);
            state.put("width", lastVideoWidth);
            state.put("height", lastVideoHeight);
        }
        return state;
    }
}
