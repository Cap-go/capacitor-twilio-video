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
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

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
        final String trackType;

        @Nullable
        final String participantSid;

        @Nullable
        VideoTrack attachedTrack;

        @Nullable
        String observerId;

        MountedEntry(@NonNull VideoTextureView videoView, @NonNull String trackType, @Nullable String participantSid) {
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

        VideoTextureView videoView = new VideoTextureView(context);
        videoView.setOpaque(false);
        videoView.setVideoScaleType(parseScaleType(scaleOption));
        videoView.setMirror(parseMirror(options.get("mirror"), trackType));

        MountedEntry entry = new MountedEntry(videoView, trackType, participantSid);
        entry.observerId = TwilioVideoSurfaceBridge.getInstance().addObserver(() -> runOnMain(() -> syncEntry(surfaceId)));
        entries.put(surfaceId, entry);
        syncEntry(surfaceId);
        return videoView;
    }

    @Override
    public void destroyView(@NonNull String surfaceId, @NonNull View view) {
        MountedEntry entry = entries.remove(surfaceId);
        if (entry != null) {
            cleanupEntry(entry);
        }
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
            entry.attachedTrack.removeSink(entry.videoView);
        }
        entry.attachedTrack = nextTrack;
        if (nextTrack != null) {
            nextTrack.addSink(entry.videoView);
        }
    }

    private void cleanupEntry(@NonNull MountedEntry entry) {
        TwilioVideoSurfaceBridge.getInstance().removeObserver(entry.observerId);
        entry.observerId = null;
        VideoTrack track = entry.attachedTrack;
        entry.attachedTrack = null;
        if (track != null) {
            runOnMain(() -> track.removeSink(entry.videoView));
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

    private static boolean parseMirror(@Nullable String raw, @NonNull String trackType) {
        if (raw == null || raw.trim().isEmpty()) {
            return "local".equals(trackType);
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return "true".equals(normalized) || "1".equals(normalized) || "yes".equals(normalized);
    }
}
