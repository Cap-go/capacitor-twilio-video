package ee.forgr.capacitor.twilio.video;

/**
 * Pure layout math for the native call overlay, kept free of Android types so it can be unit tested.
 */
final class CallOverlayLayout {

    /** Widest the status line and call controls grow on large (unfolded / tablet / landscape) screens, in dp. */
    static final int MAX_CONTROLS_WIDTH_DP = 560;

    /** Horizontal gap between the controls and the safe-area edges, in dp. */
    static final int SIDE_MARGIN_DP = 16;

    private CallOverlayLayout() {}

    /**
     * Width for the status line and controls row: the space left inside the safe-area padding and side
     * margins, capped to {@code maxWidth}. Never negative.
     */
    static int controlsWidth(int containerWidth, int paddingLeft, int paddingRight, int sideMargin, int maxWidth) {
        int available = containerWidth - paddingLeft - paddingRight - (2 * sideMargin);
        return Math.max(0, Math.min(available, maxWidth));
    }
}
