package ee.forgr.capacitor.twilio.video;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TwilioVideoFrameSizeTest {

    @Test
    public void sizeBelongsToTheCurrentAttachment() {
        TwilioVideoFrameSize size = new TwilioVideoFrameSize();
        size.begin();
        assertTrue(size.record(1280, 720));
        assertFalse(size.record(1280, 720));
        assertArrayEquals(new int[] { 1280, 720 }, size.getSize());

        size.end();
        // Twilio sends a black placeholder frame while detaching.
        assertFalse(size.record(352, 288));
        size.begin();
        assertArrayEquals(new int[] { 0, 0 }, size.getSize());

        // Same size as the previous track must still be reported.
        assertTrue(size.record(1280, 720));
        assertArrayEquals(new int[] { 1280, 720 }, size.getSize());
    }

    @Test
    public void sizeNeverMixesTwoFrames() throws InterruptedException {
        TwilioVideoFrameSize size = new TwilioVideoFrameSize();
        size.begin();
        size.record(1280, 720);
        Thread frames = new Thread(() -> {
            for (int i = 0; i < 200_000; i++) {
                size.record(720, 1280);
                size.record(1280, 720);
            }
        });
        frames.start();
        try {
            while (frames.isAlive()) {
                int[] snapshot = size.getSize();
                assertEquals(2000, snapshot[0] + snapshot[1]);
            }
        } finally {
            frames.join();
        }
    }
}
