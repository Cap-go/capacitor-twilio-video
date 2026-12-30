package ee.forgr.capacitor.twilio.video;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Locale;

/**
 * Pure option parsing and layout math shared by the canvas producer and the native view provider.
 */
final class TwilioVideoSurfaceOptions {

    static final String RESIZE_COVER = "cover";
    static final String RESIZE_CONTAIN = "contain";
    static final String RESIZE_FILL = "fill";

    private TwilioVideoSurfaceOptions() {}

    @NonNull
    static String normalizeResizeMode(@Nullable String raw) {
        String normalized = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        switch (normalized) {
            case "contain":
            case "aspectfit":
            case "aspect_fit":
            case "fit":
                return RESIZE_CONTAIN;
            case "fill":
            case "stretch":
                return RESIZE_FILL;
            default:
                return RESIZE_COVER;
        }
    }

    /**
     * Returns the explicit mirror choice, or {@code null} when the track type default applies.
     */
    @Nullable
    static Boolean parseMirrorOverride(@Nullable String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return "true".equals(normalized) || "1".equals(normalized) || "yes".equals(normalized);
    }

    /**
     * Local tracks are mirrored and remote tracks are not, unless the caller chose explicitly.
     */
    static boolean resolveMirror(@Nullable Boolean override, @NonNull String trackType) {
        return override != null ? override : "local".equals(trackType);
    }

    /**
     * Largest centered {@code {x, y, width, height}} rectangle with the frame's aspect ratio that fits the
     * available area.
     */
    @NonNull
    static int[] fitCentered(int frameWidth, int frameHeight, int areaWidth, int areaHeight) {
        if (frameWidth <= 0 || frameHeight <= 0 || areaWidth <= 0 || areaHeight <= 0) {
            return new int[] { 0, 0, Math.max(0, areaWidth), Math.max(0, areaHeight) };
        }
        double scale = Math.min((double) areaWidth / frameWidth, (double) areaHeight / frameHeight);
        int width = Math.min(areaWidth, Math.max(1, (int) Math.round(frameWidth * scale)));
        int height = Math.min(areaHeight, Math.max(1, (int) Math.round(frameHeight * scale)));
        return new int[] { (areaWidth - width) / 2, (areaHeight - height) / 2, width, height };
    }
}
