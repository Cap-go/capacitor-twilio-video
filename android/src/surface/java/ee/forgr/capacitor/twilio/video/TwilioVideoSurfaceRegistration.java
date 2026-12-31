package ee.forgr.capacitor.twilio.video;

import android.content.Context;
import app.capgo.nativesurface.core.NativeSurfaceManager;
import app.capgo.nativesurface.core.NativeSurfaceProducerFactory;
import app.capgo.nativesurface.core.NativeSurfaceRegistry;
import app.capgo.nativesurface.plugin.CapacitorNativeSurfacePlugin;
import com.getcapacitor.Bridge;

final class TwilioVideoSurfaceRegistration {

    private TwilioVideoSurfaceRegistration() {}

    static void register(Context context, Bridge bridge) {
        // Apps turn this on with plugins.CapacitorTwilioVideo.nativeSurface; they never register NativeSurface themselves.
        CapacitorNativeSurfacePlugin.ensureRegistered(bridge);
        Context appContext = context != null ? context.getApplicationContext() : null;
        if (appContext != null) {
            NativeSurfaceManager.setApplicationContext(appContext);
        }
        NativeSurfaceRegistry.registerProducer("twilio-video", (NativeSurfaceProducerFactory) TwilioVideoSurfaceProducer::new);
        NativeSurfaceRegistry.registerViewProvider(TwilioVideoViewProvider.getInstance());
    }
}
