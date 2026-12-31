package ee.forgr.capacitor.twilio.video;

import androidx.annotation.NonNull;
import java.util.function.BooleanSupplier;

/**
 * Repeats the black frame of a canvas without a track. The web decoder may drop a frame under backlog and then wait
 * for a keyframe, which the encoder can only produce from a new frame.
 */
final class TwilioVideoDetachedClear implements Runnable {

    static final long INTERVAL_MS = 500;

    /** The part of {@link android.os.Handler} this class needs. */
    interface Scheduler {
        void postDelayed(@NonNull Runnable task, long delayMs);

        void remove(@NonNull Runnable task);
    }

    private final Scheduler scheduler;
    private final BooleanSupplier drawBlack;

    /**
     * @param drawBlack draws one black frame and returns whether to repeat it, {@code false} once a track is attached
     *     or the producer stopped
     */
    TwilioVideoDetachedClear(@NonNull Scheduler scheduler, @NonNull BooleanSupplier drawBlack) {
        this.scheduler = scheduler;
        this.drawBlack = drawBlack;
    }

    /** Draws as soon as possible, and replaces a repeat that is already scheduled. */
    void start() {
        scheduler.remove(this);
        scheduler.postDelayed(this, 0);
    }

    @Override
    public void run() {
        // start() may have queued another run while this one was scheduling its repeat. Keep only one.
        scheduler.remove(this);
        if (drawBlack.getAsBoolean()) {
            scheduler.postDelayed(this, INTERVAL_MS);
        }
    }
}
