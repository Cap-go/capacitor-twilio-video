package ee.forgr.capacitor.twilio.video;

import android.content.Context;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import com.twilio.video.VideoTextureView;

/**
 * Sizes a {@link VideoTextureView} for the requested resize mode.
 *
 * <p>{@link VideoTextureView} always crops frames to its own bounds once it has an exact size, so
 * {@code contain} and {@code fill} lay it out at the frame's aspect ratio (nothing is cropped) and
 * {@code fill} then stretches that uncropped view over the whole container.
 */
final class TwilioVideoContainer extends ViewGroup {

    private final VideoTextureView videoView;
    private final String resizeMode;
    private int frameWidth = 0;
    private int frameHeight = 0;

    TwilioVideoContainer(@NonNull Context context, @NonNull VideoTextureView videoView, @NonNull String resizeMode) {
        super(context);
        this.videoView = videoView;
        this.resizeMode = resizeMode;
        addView(videoView);
    }

    /** Must be called on the main thread with the rotated (display) frame size. */
    void setFrameSize(int width, int height) {
        if (frameWidth == width && frameHeight == height) {
            return;
        }
        frameWidth = width;
        frameHeight = height;
        requestLayout();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = getDefaultSize(0, widthMeasureSpec);
        int height = getDefaultSize(0, heightMeasureSpec);
        setMeasuredDimension(width, height);
        int[] rect = childRect(width, height);
        videoView.measure(
            MeasureSpec.makeMeasureSpec(rect[2], MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(rect[3], MeasureSpec.EXACTLY)
        );
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int width = right - left;
        int height = bottom - top;
        int[] rect = childRect(width, height);
        videoView.layout(rect[0], rect[1], rect[0] + rect[2], rect[1] + rect[3]);

        boolean stretch = TwilioVideoSurfaceOptions.RESIZE_FILL.equals(resizeMode) && rect[2] > 0 && rect[3] > 0;
        videoView.setPivotX(rect[2] / 2f);
        videoView.setPivotY(rect[3] / 2f);
        videoView.setScaleX(stretch ? (float) width / rect[2] : 1f);
        videoView.setScaleY(stretch ? (float) height / rect[3] : 1f);
    }

    private int[] childRect(int width, int height) {
        if (TwilioVideoSurfaceOptions.RESIZE_COVER.equals(resizeMode)) {
            return new int[] { 0, 0, width, height };
        }
        return TwilioVideoSurfaceOptions.fitCentered(frameWidth, frameHeight, width, height);
    }
}
