package ee.forgr.capacitor.twilio.video;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TwilioVideoSurfaceOptionsTest {

    @Test
    public void mirrorDefaultFollowsTrackTypeUnlessOverridden() {
        Boolean unset = TwilioVideoSurfaceOptions.parseMirrorOverride(null);
        assertNull(unset);
        assertNull(TwilioVideoSurfaceOptions.parseMirrorOverride("  "));
        assertTrue(TwilioVideoSurfaceOptions.resolveMirror(unset, "local"));
        assertFalse(TwilioVideoSurfaceOptions.resolveMirror(unset, "remote"));

        Boolean on = TwilioVideoSurfaceOptions.parseMirrorOverride(" TRUE ");
        Boolean off = TwilioVideoSurfaceOptions.parseMirrorOverride("false");
        assertTrue(TwilioVideoSurfaceOptions.resolveMirror(on, "remote"));
        assertFalse(TwilioVideoSurfaceOptions.resolveMirror(off, "local"));
    }

    @Test
    public void containLetterboxesInsideTheSurface() {
        // 16:9 frame on a square surface: bands above and below.
        assertArrayEquals(new int[] { 0, 157, 720, 405 }, TwilioVideoSurfaceOptions.fitCentered(1920, 1080, 720, 720));
        // Portrait frame on a square surface: bands left and right.
        assertArrayEquals(new int[] { 157, 0, 405, 720 }, TwilioVideoSurfaceOptions.fitCentered(1080, 1920, 720, 720));
        // Same aspect ratio: full surface.
        assertArrayEquals(new int[] { 0, 0, 640, 360 }, TwilioVideoSurfaceOptions.fitCentered(1280, 720, 640, 360));
        // Frame size not known yet: full surface.
        assertArrayEquals(new int[] { 0, 0, 640, 360 }, TwilioVideoSurfaceOptions.fitCentered(0, 0, 640, 360));
    }

    @Test
    public void normalizesResizeModes() {
        assertEquals("contain", TwilioVideoSurfaceOptions.normalizeResizeMode("Aspect_Fit"));
        assertEquals("fill", TwilioVideoSurfaceOptions.normalizeResizeMode("stretch"));
        assertEquals("cover", TwilioVideoSurfaceOptions.normalizeResizeMode(null));
        assertEquals("cover", TwilioVideoSurfaceOptions.normalizeResizeMode("unknown"));
    }
}
