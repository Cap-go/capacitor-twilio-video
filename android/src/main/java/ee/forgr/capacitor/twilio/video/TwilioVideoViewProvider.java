package ee.forgr.capacitor.twilio.video;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.capgo.nativesurface.core.NativeViewProvider;
import com.twilio.video.VideoScaleType;
import com.twilio.video.VideoTextureView;
import com.twilio.video.VideoTrack;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import tvi.webrtc.RendererCommon;

/**
 * Mode B {@link NativeViewProvider} ({@code twilio-video-view}) hosting a Twilio
 * {@link VideoTextureView} inside {@code @capgo/capacitor-native-surface}'s native view host.
 */
public final class TwilioVideoViewProvider implements NativeViewProvider {

    private static final String VIEW_TYPE = "twilio-video-view";
    private static final TwilioVideoViewProvider INSTANCE = new TwilioVideoViewProvider();

    private static final class MountedEntry {

        @NonNull
        final VideoTextureView videoView;

        @NonNull
        final TwilioVideoContainer container;

        @NonNull
        final String trackType;

        @Nullable
        final String participantSid;

        @Nullable
        VideoTrack attachedTrack;

        @Nullable
        String observerId;

        int frameWidth = 0;
        int frameHeight = 0;

        MountedEntry(
            @NonNull VideoTextureView videoView,
            @NonNull TwilioVideoContainer container,
            @NonNull String trackType,
            @Nullable String participantSid
        ) {
            this.videoView = videoView;
            this.container = container;
            this.trackType = trackType;
            this.participantSid = participantSid;
        }
    }

    @Nullable
    private volatile Handler mainHandler;

    private final Map<String, MountedEntry> entries = new ConcurrentHashMap<>();

    private TwilioVideoViewProvider() {}

    @NonNull
    public static TwilioVideoViewProvider getInstance() {
        return INSTANCE;
    }

    @NonNull
    @Override
    public String getViewType() {
        return VIEW_TYPE;
    }

    @NonNull
    @Override
    public View createView(@NonNull Context context, @NonNull String surfaceId, @NonNull Map<String, String> options) {
        MountedEntry previous = entries.remove(surfaceId);
        if (previous != null) {
            cleanupEntry(previous);
        }

        String trackType = TwilioVideoSurfaceBridge.normalizeTrackType(options.get("trackType"));
        String participantSid = TwilioVideoSurfaceBridge.normalizeParticipantSid(options.get("participantSid"));
        String scaleOption = options.get("resizeMode") != null ? options.get("resizeMode") : options.get("scaleType");

        VideoTextureView videoView = new VideoTextureView(context);
        videoView.setOpaque(false);
        videoView.setVideoScaleType(parseScaleType(scaleOption));
        videoView.setMirror(
            TwilioVideoSurfaceOptions.resolveMirror(TwilioVideoSurfaceOptions.parseMirrorOverride(options.get("mirror")), trackType)
        );

        TwilioVideoContainer container = new TwilioVideoContainer(
            context,
            videoView,
            TwilioVideoSurfaceOptions.normalizeResizeMode(scaleOption)
        );
        MountedEntry entry = new MountedEntry(videoView, container, trackType, participantSid);
        videoView.setListener(
            new RendererCommon.RendererEvents() {
                @Override
                public void onFirstFrameRendered() {}

                @Override
                public void onFrameResolutionChanged(int width, int height, int rotation) {
                    boolean rotated = rotation % 180 != 0;
                    int displayWidth = rotated ? height : width;
                    int displayHeight = rotated ? width : height;
                    runOnMain(() -> {
                        entry.frameWidth = displayWidth;
                        entry.frameHeight = displayHeight;
                        container.setFrameSize(displayWidth, displayHeight);
                    });
                }
            }
        );
        entry.observerId = TwilioVideoSurfaceBridge.getInstance().addObserver(() -> runOnMain(() -> syncEntry(surfaceId)));
        entries.put(surfaceId, entry);
        syncEntry(surfaceId);
        return container;
    }

    @Override
    public void destroyView(@NonNull String surfaceId, @NonNull View view) {
        MountedEntry entry = entries.remove(surfaceId);
        if (entry != null) {
            cleanupEntry(entry);
        }
    }

    /**
     * Reports the live attachment state of a mounted view. The callback runs on the main thread.
     */
    void queryState(@NonNull String surfaceId, @NonNull Consumer<Map<String, Object>> callback) {
        runOnMain(() -> {
            MountedEntry entry = entries.get(surfaceId);
            boolean attached = entry != null && entry.attachedTrack != null;
            Map<String, Object> state = new HashMap<>();
            state.put("attached", attached);
            state.put("width", attached ? entry.frameWidth : 0);
            state.put("height", attached ? entry.frameHeight : 0);
            if (entry != null) {
                state.put("trackType", entry.trackType);
                state.put("participantSid", entry.participantSid != null ? entry.participantSid : "");
            }
            callback.accept(state);
        });
    }

    private void syncEntry(@NonNull String surfaceId) {
        MountedEntry entry = entries.get(surfaceId);
        if (entry == null) {
            return;
        }

        VideoTrack nextTrack = TwilioVideoSurfaceBridge.getInstance().resolveTrack(entry.trackType, entry.participantSid);
        if (entry.attachedTrack == nextTrack) {
            return;
        }

        if (entry.attachedTrack != null) {
            TwilioVideoSurfaceBridge.removeSink(entry.attachedTrack, entry.videoView);
        }
        boolean attached = nextTrack != null && TwilioVideoSurfaceBridge.addSink(nextTrack, entry.videoView);
        entry.attachedTrack = attached ? nextTrack : null;
    }

    private void cleanupEntry(@NonNull MountedEntry entry) {
        TwilioVideoSurfaceBridge.getInstance().removeObserver(entry.observerId);
        entry.observerId = null;
        VideoTrack track = entry.attachedTrack;
        entry.attachedTrack = null;
        if (track != null) {
            runOnMain(() -> TwilioVideoSurfaceBridge.removeSink(track, entry.videoView));
        }
    }

    private void runOnMain(@NonNull Runnable action) {
        Looper mainLooper = Looper.getMainLooper();
        if (Looper.myLooper() == mainLooper) {
            action.run();
        } else {
            Handler handler = mainHandler;
            if (handler == null) {
                handler = new Handler(mainLooper);
                mainHandler = handler;
            }
            handler.post(action);
        }
    }

    @NonNull
    private static VideoScaleType parseScaleType(@Nullable String raw) {
        if (raw == null) {
            return VideoScaleType.ASPECT_FILL;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if ("contain".equals(normalized) || "aspectfit".equals(normalized) || "aspect_fit".equals(normalized) || "fit".equals(normalized)) {
            return VideoScaleType.ASPECT_FIT;
        }
        if ("balanced".equals(normalized) || "aspect_balanced".equals(normalized)) {
            return VideoScaleType.ASPECT_BALANCED;
        }
        return VideoScaleType.ASPECT_FILL;
    }
}
