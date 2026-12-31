package ee.forgr.capacitor.twilio.video;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class TwilioVideoDetachedClearTest {

    private static final class FakeScheduler implements TwilioVideoDetachedClear.Scheduler {

        final List<Runnable> tasks = new ArrayList<>();
        final List<Long> delays = new ArrayList<>();

        @Override
        public void postDelayed(@NonNull Runnable task, long delayMs) {
            tasks.add(task);
            delays.add(delayMs);
        }

        @Override
        public void remove(@NonNull Runnable task) {
            for (int i = tasks.size() - 1; i >= 0; i--) {
                if (tasks.get(i) == task) {
                    tasks.remove(i);
                    delays.remove(i);
                }
            }
        }

        void runNext() {
            delays.remove(0);
            tasks.remove(0).run();
        }
    }

    private final FakeScheduler scheduler = new FakeScheduler();
    private boolean detached = true;
    private int frames = 0;
    private final TwilioVideoDetachedClear clear = new TwilioVideoDetachedClear(scheduler, () -> {
        if (detached) {
            frames++;
        }
        return detached;
    });

    @Test
    public void repeatsTheBlackFrameUntilNoLongerDetached() {
        clear.start();
        assertEquals(List.of(0L), scheduler.delays);

        scheduler.runNext();
        scheduler.runNext();
        assertEquals(2, frames);
        assertEquals(List.of(TwilioVideoDetachedClear.INTERVAL_MS), scheduler.delays);

        // A track was attached or the producer stopped.
        detached = false;
        scheduler.runNext();
        assertEquals(2, frames);
        assertTrue(scheduler.tasks.isEmpty());
    }

    @Test
    public void detachingAgainKeepsASingleRepeat() {
        clear.start();
        scheduler.runNext();

        // Attached and detached again before the pending repeat ran.
        clear.start();
        assertEquals(List.of(0L), scheduler.delays);

        // start() racing with a run leaves two entries, the next run drops the extra one.
        scheduler.postDelayed(clear, TwilioVideoDetachedClear.INTERVAL_MS);
        scheduler.runNext();
        assertEquals(List.of(TwilioVideoDetachedClear.INTERVAL_MS), scheduler.delays);
    }
}
