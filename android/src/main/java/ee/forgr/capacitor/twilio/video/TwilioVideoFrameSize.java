package ee.forgr.capacitor.twilio.video;

/**
 * Display size of the current track attachment, {@code 0} until it delivers a frame.
 */
final class TwilioVideoFrameSize {

    private boolean active = false;
    private int width = 0;
    private int height = 0;

    /** Starts recording for a newly attached track. */
    synchronized void begin() {
        active = true;
        width = 0;
        height = 0;
    }

    /** Forgets the size and ignores frames until {@link #begin()}, such as Twilio's black detach frame. */
    synchronized void end() {
        active = false;
        width = 0;
        height = 0;
    }

    /** Returns whether the size changed. */
    synchronized boolean record(int nextWidth, int nextHeight) {
        if (!active || (width == nextWidth && height == nextHeight)) {
            return false;
        }
        width = nextWidth;
        height = nextHeight;
        return true;
    }

    /** Returns {@code {width, height}}, read together so both values describe the same frame. */
    synchronized int[] getSize() {
        return new int[] { width, height };
    }
}
