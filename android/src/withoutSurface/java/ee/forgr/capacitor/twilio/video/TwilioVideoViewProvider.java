package ee.forgr.capacitor.twilio.video;

import androidx.annotation.NonNull;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/** Built without Native Surface: no TwilioVideoSurface views are ever mounted. */
final class TwilioVideoViewProvider {

    private static final TwilioVideoViewProvider INSTANCE = new TwilioVideoViewProvider();

    private TwilioVideoViewProvider() {}

    @NonNull
    static TwilioVideoViewProvider getInstance() {
        return INSTANCE;
    }

    void queryState(@NonNull String surfaceId, @NonNull Consumer<Map<String, Object>> callback) {
        Map<String, Object> state = new HashMap<>();
        state.put("attached", false);
        state.put("width", 0);
        state.put("height", 0);
        callback.accept(state);
    }
}
