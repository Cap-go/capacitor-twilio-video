package ee.forgr.capacitor.twilio.video;

import android.content.Context;
import androidx.annotation.NonNull;
import com.twilio.video.VideoTextureView;
import java.util.function.BiConsumer;
import tvi.webrtc.VideoFrame;

/**
 * Records the size of every frame. The SDK's own resolution callback is not enough: it stays silent when a
 * new track has the same size as the previous one.
 */
final class TwilioVideoSizedTextureView extends VideoTextureView {

    final TwilioVideoFrameSize frameSize = new TwilioVideoFrameSize();
    private final BiConsumer<Integer, Integer> onSizeChanged;

    TwilioVideoSizedTextureView(@NonNull Context context, @NonNull BiConsumer<Integer, Integer> onSizeChanged) {
        super(context);
        this.onSizeChanged = onSizeChanged;
    }

    @Override
    public void onFrame(VideoFrame frame) {
        int width = frame.getRotatedWidth();
        int height = frame.getRotatedHeight();
        if (frameSize.record(width, height)) {
            onSizeChanged.accept(width, height);
        }
        super.onFrame(frame);
    }
}
