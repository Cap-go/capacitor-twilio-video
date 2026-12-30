package ee.forgr.capacitor.twilio.video;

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
        assertEquals(1280, size.getWidth());

        size.end();
        // Twilio sends a black placeholder frame while detaching.
        assertFalse(size.record(352, 288));
        size.begin();
        assertEquals(0, size.getWidth());
        assertEquals(0, size.getHeight());

        // Same size as the previous track must still be reported.
        assertTrue(size.record(1280, 720));
        assertEquals(720, size.getHeight());
    }
}
