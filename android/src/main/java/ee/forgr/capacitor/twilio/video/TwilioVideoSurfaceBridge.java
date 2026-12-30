package ee.forgr.capacitor.twilio.video;

import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.twilio.video.LocalVideoTrack;
import com.twilio.video.RemoteParticipant;
import com.twilio.video.RemoteVideoTrack;
import com.twilio.video.RemoteVideoTrackPublication;
import com.twilio.video.Room;
import com.twilio.video.VideoTrack;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import tvi.webrtc.VideoSink;

/**
 * Thread-safe shared track registry bridging active Twilio Video room tracks
 * to {@code @capgo/capacitor-native-surface} Mode A producers ({@code twilio-video})
 * and Mode B native views ({@code twilio-video-view}).
 */
public final class TwilioVideoSurfaceBridge {

    private static final String TAG = "TwilioVideoSurface";
    private static final TwilioVideoSurfaceBridge INSTANCE = new TwilioVideoSurfaceBridge();

    private static final class RemoteTrackEntry {

        @Nullable
        final String sid;

        @Nullable
        final String identity;

        @NonNull
        final RemoteVideoTrack track;

        RemoteTrackEntry(@Nullable String sid, @Nullable String identity, @NonNull RemoteVideoTrack track) {
            this.sid = sid;
            this.identity = identity;
            this.track = track;
        }
    }

    private final Object lock = new Object();

    @Nullable
    private LocalVideoTrack localTrack;

    private final List<RemoteTrackEntry> remoteEntries = new ArrayList<>();
    private final Map<String, Runnable> observers = new ConcurrentHashMap<>();

    private TwilioVideoSurfaceBridge() {}

    @NonNull
    public static TwilioVideoSurfaceBridge getInstance() {
        return INSTANCE;
    }

    public void updateLocalTrack(@Nullable LocalVideoTrack track) {
        boolean changed;
        synchronized (lock) {
            changed = localTrack != track;
            localTrack = track;
        }
        if (changed) {
            notifyObservers();
        }
    }

    public void syncRemoteTracks(@Nullable Room room) {
        List<RemoteTrackEntry> nextEntries = new ArrayList<>();
        if (room != null) {
            for (RemoteParticipant participant : room.getRemoteParticipants()) {
                for (RemoteVideoTrackPublication publication : participant.getRemoteVideoTracks()) {
                    if (publication.isTrackSubscribed() && publication.getRemoteVideoTrack() != null) {
                        nextEntries.add(
                            new RemoteTrackEntry(participant.getSid(), participant.getIdentity(), publication.getRemoteVideoTrack())
                        );
                        break;
                    }
                }
            }
        }

        synchronized (lock) {
            remoteEntries.clear();
            remoteEntries.addAll(nextEntries);
        }
        notifyObservers();
    }

    public void clearAllTracks() {
        synchronized (lock) {
            localTrack = null;
            remoteEntries.clear();
        }
        notifyObservers();
    }

    @Nullable
    public VideoTrack resolveTrack(@Nullable String trackType, @Nullable String participantSid) {
        String normalizedType = normalizeTrackType(trackType);
        String normalizedSid = normalizeParticipantSid(participantSid);

        synchronized (lock) {
            if ("local".equals(normalizedType)) {
                return localTrack != null && localTrack.isEnabled() ? localTrack : null;
            }

            if (normalizedSid != null) {
                for (RemoteTrackEntry entry : remoteEntries) {
                    if (normalizedSid.equals(entry.sid)) {
                        return entry.track;
                    }
                }
                for (RemoteTrackEntry entry : remoteEntries) {
                    if (normalizedSid.equals(entry.identity)) {
                        return entry.track;
                    }
                }
                return null;
            }

            return remoteEntries.isEmpty() ? null : remoteEntries.get(0).track;
        }
    }

    @NonNull
    public String addObserver(@NonNull Runnable observer) {
        String id = UUID.randomUUID().toString();
        observers.put(id, observer);
        return id;
    }

    public void removeObserver(@Nullable String id) {
        if (id != null) {
            observers.remove(id);
        }
    }

    @NonNull
    public static String normalizeTrackType(@Nullable String raw) {
        if (raw == null) {
            return "remote";
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        return "local".equals(trimmed) ? "local" : "remote";
    }

    @Nullable
    public static String normalizeParticipantSid(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * Adds a sink, tolerating a track that was released in the meantime.
     * {@link LocalVideoTrack} throws {@link IllegalStateException} once released.
     */
    static boolean addSink(@NonNull VideoTrack track, @NonNull VideoSink sink) {
        try {
            track.addSink(sink);
            return true;
        } catch (IllegalStateException released) {
            Log.w(TAG, "Skipped attaching to a released Twilio video track", released);
            return false;
        }
    }

    /**
     * Removes a sink, tolerating a released track: releasing already dropped all of its sinks.
     */
    static void removeSink(@NonNull VideoTrack track, @NonNull VideoSink sink) {
        try {
            track.removeSink(sink);
        } catch (IllegalStateException released) {
            Log.w(TAG, "Twilio video track was already released before detaching", released);
        }
    }

    private void notifyObservers() {
        for (Runnable observer : observers.values()) {
            observer.run();
        }
    }
}
