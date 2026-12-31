package ee.forgr.capacitor.twilio.video;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.capgo.nativesurface.core.NativeViewProvider;
import com.twilio.video.VideoScaleType;
import com.twilio.video.VideoTrack;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Mode B {@link NativeViewProvider} ({@code twilio-video-view}) hosting a Twilio
 * {@link com.twilio.video.VideoTextureView} inside {@code @capgo/capacitor-native-surface}'s native view host.
 */
public final class TwilioVideoViewProvider implements NativeViewProvider {

    private static final String VIEW_TYPE = "twilio-video-view";
    private static final TwilioVideoViewProvider INSTANCE = new TwilioVideoViewProvider();

    private static final class MountedEntry {

        @NonNull
        final TwilioVideoSizedTextureView videoView;

        @NonNull
        final String trackType;

        @Nullable
        final String participantSid;

        @Nullable
        VideoTrack attachedTrack;

        @Nullable
        String observerId;

        MountedEntry(@NonNull TwilioVideoSizedTextureView videoView, @NonNull String trackType, @Nullable String participantSid) {
            this.videoView = videoView;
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

        AtomicReference<TwilioVideoContainer> containerRef = new AtomicReference<>();
        TwilioVideoSizedTextureView videoView = new TwilioVideoSizedTextureView(context, (width, height) ->
            runOnMain(() -> containerRef.get().setFrameSize(width, height))
        );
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
        containerRef.set(container);
        MountedEntry entry = new MountedEntry(videoView, trackType, participantSid);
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
            int[] size = attached ? entry.videoView.frameSize.getSize() : new int[] { 0, 0 };
            state.put("width", size[0]);
            state.put("height", size[1]);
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

        entry.videoView.frameSize.end();
        if (entry.attachedTrack != null) {
            TwilioVideoSurfaceBridge.removeSink(entry.attachedTrack, entry.videoView);
        }
        // removeSink() has returned, so every frame from here on belongs to the next track.
        entry.videoView.frameSize.begin();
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
