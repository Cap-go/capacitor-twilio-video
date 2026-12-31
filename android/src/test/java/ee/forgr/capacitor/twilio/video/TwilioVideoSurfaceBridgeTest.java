package ee.forgr.capacitor.twilio.video;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public class TwilioVideoSurfaceBridgeTest {

    @Test
    public void normalizesTrackTypesAndParticipantSids() {
        assertEquals("local", TwilioVideoSurfaceBridge.normalizeTrackType("local"));
        assertEquals("local", TwilioVideoSurfaceBridge.normalizeTrackType(" LOCAL "));
        assertEquals("remote", TwilioVideoSurfaceBridge.normalizeTrackType("remote"));
        assertEquals("remote", TwilioVideoSurfaceBridge.normalizeTrackType(null));
        assertEquals("remote", TwilioVideoSurfaceBridge.normalizeTrackType("unknown"));

        assertNull(TwilioVideoSurfaceBridge.normalizeParticipantSid(null));
        assertNull(TwilioVideoSurfaceBridge.normalizeParticipantSid("   "));
        assertEquals("PA123", TwilioVideoSurfaceBridge.normalizeParticipantSid(" PA123 "));
    }

    @Test
    public void clearsTracksAndNotifiesObservers() {
        TwilioVideoSurfaceBridge bridge = TwilioVideoSurfaceBridge.getInstance();
        AtomicInteger notifications = new AtomicInteger(0);
        String observerId = bridge.addObserver(notifications::incrementAndGet);
        try {
            bridge.clearAllTracks();
            assertEquals(1, notifications.get());
            assertNull(bridge.resolveTrack("local", null));
            assertNull(bridge.resolveTrack("remote", null));
            assertNull(bridge.resolveTrack("remote", "PA123"));
        } finally {
            bridge.removeObserver(observerId);
        }
    }

    @Test
    public void exposesExpectedProducerAndViewIdentifiers() {
        TwilioVideoSurfaceProducer producer = new TwilioVideoSurfaceProducer();
        assertEquals("twilio-video", producer.getProducerType());
        assertEquals("twilio-video-view", TwilioVideoViewProvider.getInstance().getViewType());
    }
}
