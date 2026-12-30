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
import java.util.Locale;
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
 * Receives frames from Twilio's {@link VideoTrack} via {@link VideoSink} and draws them directly
 * into the hardware MediaCodec input {@link Surface} using WebRTC's EGL/OpenGL ES pipeline.
 */
public class TwilioVideoSurfaceProducer implements NativeSurfaceProducer, VideoSink {

    private static final String TAG = "TwilioVideoSurface";
    private static final String PRODUCER_TYPE = "twilio-video";

    private final Object stateLock = new Object();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean renderScheduled = new AtomicBoolean(false);
    private final AtomicReference<VideoFrame> pendingFrame = new AtomicReference<>(null);

    @Nullable
    private volatile Function0<Unit> onFrameSubmitted;

    @Nullable
    private VideoTrack attachedTrack;

    @Nullable
    private String bridgeObserverId;

    @NonNull
    private String trackType = "remote";

    @Nullable
    private String participantSid;

    @NonNull
    private String resizeMode = "cover";

    private boolean mirror = false;
    private volatile int lastVideoWidth = 0;
    private volatile int lastVideoHeight = 0;

    @Nullable
    private HandlerThread eglThread;

    @Nullable
    private Handler eglHandler;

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
        String resolvedResize = normalizeResizeMode(
            options.get("resizeMode") != null ? options.get("resizeMode") : options.get("scaleType")
        );
        boolean resolvedMirror = parseMirror(options.get("mirror"), resolvedType);

        HandlerThread thread = new HandlerThread("TwilioVideoSurfaceEGL-" + config.getSurfaceId());
        thread.start();
        Handler handler = new Handler(thread.getLooper());

        synchronized (stateLock) {
            this.trackType = resolvedType;
            this.participantSid = resolvedSid;
            this.resizeMode = resolvedResize;
            this.mirror = resolvedMirror;
            this.onFrameSubmitted = onFrameSubmitted;
            this.eglThread = thread;
            this.eglHandler = handler;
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

        VideoTrack previousTrack;
        String observerId;
        HandlerThread thread;
        Handler handler;

        synchronized (stateLock) {
            previousTrack = attachedTrack;
            attachedTrack = null;
            observerId = bridgeObserverId;
            bridgeObserverId = null;
            onFrameSubmitted = null;
            thread = eglThread;
            eglThread = null;
            handler = eglHandler;
            eglHandler = null;
        }

        TwilioVideoSurfaceBridge.getInstance().removeObserver(observerId);
        if (previousTrack != null) {
            previousTrack.removeSink(this);
        }

        VideoFrame leftover = pendingFrame.getAndSet(null);
        if (leftover != null) {
            leftover.release();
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
                    mirror = parseMirror(payload.get("mirror"), trackType);
                }
                if (payload.containsKey("resizeMode")) {
                    resizeMode = normalizeResizeMode(payload.get("resizeMode"));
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

    @Override
    public void onFrame(@NonNull VideoFrame frame) {
        if (!running.get()) {
            return;
        }

        Handler handler;
        synchronized (stateLock) {
            handler = eglHandler;
        }
        if (handler == null) {
            return;
        }

        frame.retain();
        VideoFrame dropped = pendingFrame.getAndSet(frame);
        if (dropped != null) {
            dropped.release();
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
            base.createSurface(inputSurface);
            base.makeCurrent();
            eglBase = base;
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
        VideoFrame frame = pendingFrame.getAndSet(null);
        if (frame == null) {
            return;
        }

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
            lastVideoWidth = frameWidth;
            lastVideoHeight = frameHeight;

            boolean shouldMirror;
            String currentResizeMode;
            synchronized (stateLock) {
                shouldMirror = mirror;
                currentResizeMode = resizeMode;
            }

            updateDrawMatrix(frameWidth, frameHeight, surfaceWidth, surfaceHeight, shouldMirror, currentResizeMode);

            GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight);
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);

            frameDrawer.drawFrame(i420Frame, glDrawer, drawMatrix, 0, 0, surfaceWidth, surfaceHeight);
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

        if (frameWidth > 0 && frameHeight > 0 && surfaceWidth > 0 && surfaceHeight > 0 && !"fill".equals(currentResizeMode)) {
            float frameAspect = (float) frameWidth / (float) frameHeight;
            float surfaceAspect = (float) surfaceWidth / (float) surfaceHeight;
            float scaleX = 1f;
            float scaleY = 1f;

            if ("contain".equals(currentResizeMode)) {
                if (frameAspect > surfaceAspect) {
                    scaleY = frameAspect / surfaceAspect;
                } else {
                    scaleX = surfaceAspect / frameAspect;
                }
            } else {
                // Default "cover" (aspect fill)
                if (frameAspect > surfaceAspect) {
                    scaleX = surfaceAspect / frameAspect;
                } else {
                    scaleY = frameAspect / surfaceAspect;
                }
            }

            matrix.preScale(scaleX, scaleY);
        }

        matrix.preTranslate(-0.5f, -0.5f);
    }

    private void reattachTrack() {
        String targetType;
        String targetSid;
        VideoTrack previousTrack;

        synchronized (stateLock) {
            if (!running.get()) {
                return;
            }
            targetType = trackType;
            targetSid = participantSid;
            previousTrack = attachedTrack;
        }

        VideoTrack nextTrack = TwilioVideoSurfaceBridge.getInstance().resolveTrack(targetType, targetSid);
        if (previousTrack == nextTrack) {
            return;
        }

        if (previousTrack != null) {
            previousTrack.removeSink(this);
        }

        synchronized (stateLock) {
            if (!running.get()) {
                attachedTrack = null;
                return;
            }
            attachedTrack = nextTrack;
        }

        if (nextTrack != null) {
            nextTrack.addSink(this);
        }
    }

    @NonNull
    private Map<String, Object> buildStateMap() {
        Map<String, Object> state = new HashMap<>();
        synchronized (stateLock) {
            state.put("trackType", trackType);
            state.put("participantSid", participantSid != null ? participantSid : "");
            state.put("attached", attachedTrack != null);
            state.put("width", lastVideoWidth);
            state.put("height", lastVideoHeight);
        }
        return state;
    }

    @NonNull
    private static String normalizeResizeMode(@Nullable String raw) {
        if (raw == null) {
            return "cover";
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if ("contain".equals(normalized) || "aspectfit".equals(normalized) || "aspect_fit".equals(normalized) || "fit".equals(normalized)) {
            return "contain";
        }
        if ("fill".equals(normalized) || "stretch".equals(normalized)) {
            return "fill";
        }
        return "cover";
    }

    private static boolean parseMirror(@Nullable String raw, @NonNull String trackType) {
        if (raw == null || raw.trim().isEmpty()) {
            return "local".equals(trackType);
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return "true".equals(normalized) || "1".equals(normalized) || "yes".equals(normalized);
    }
}
