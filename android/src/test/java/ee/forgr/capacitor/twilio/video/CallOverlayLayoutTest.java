package ee.forgr.capacitor.twilio.video;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class CallOverlayLayoutTest {

    @Test
    public void narrowCoverScreenUsesAvailableWidthInsideSafeArea() {
        // 1080 px folded cover screen, 3.0 density: 16dp margins = 48 px each side.
        assertEquals(984, CallOverlayLayout.controlsWidth(1080, 0, 0, 48, 1680));
    }

    @Test
    public void wideUnfoldedScreenIsCappedToMaxWidth() {
        // 2076 px unfolded inner screen at 2.625 density: max 560dp = 1470 px.
        assertEquals(1470, CallOverlayLayout.controlsWidth(2076, 0, 0, 42, 1470));
    }

    @Test
    public void safeAreaPaddingIsExcluded() {
        // Landscape with a 132 px cutout on the left and 63 px navigation bar on the right.
        assertEquals(2400 - 132 - 63 - 96, CallOverlayLayout.controlsWidth(2400, 132, 63, 48, 5000));
    }

    @Test
    public void neverNegative() {
        assertEquals(0, CallOverlayLayout.controlsWidth(50, 30, 30, 16, 560));
    }
}
