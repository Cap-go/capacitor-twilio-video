package ee.forgr.capacitor.twilio.video;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class TwilioVideoSurfaceProducerTest {

    @Test
    public void exposesExpectedProducerAndViewIdentifiers() {
        TwilioVideoSurfaceProducer producer = new TwilioVideoSurfaceProducer();
        assertEquals("twilio-video", producer.getProducerType());
        assertEquals("twilio-video-view", TwilioVideoViewProvider.getInstance().getViewType());
    }
}
