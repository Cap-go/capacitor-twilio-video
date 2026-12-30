import CoreGraphics
import CoreImage
import CoreVideo
import Foundation

/// How a video frame is fitted into the requested output size.
enum TwilioVideoResizeMode: Equatable {
    case cover
    case contain
    case fill

    init(option raw: String?) {
        switch raw?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
        case "contain", "aspectfit", "aspect_fit", "fit":
            self = .contain
        case "fill", "stretch":
            self = .fill
        default:
            self = .cover
        }
    }

    /// Centered rectangle that the whole upright frame occupies in the output. It exceeds the output for `cover`.
    func targetRect(frame: CGSize, output: CGSize) -> CGRect {
        guard frame.width > 0, frame.height > 0 else {
            return CGRect(origin: .zero, size: output)
        }
        let scaleX = output.width / frame.width
        let scaleY = output.height / frame.height
        let size: CGSize
        switch self {
        case .cover:
            let scale = max(scaleX, scaleY)
            size = CGSize(width: frame.width * scale, height: frame.height * scale)
        case .contain:
            let scale = min(scaleX, scaleY)
            size = CGSize(width: (frame.width * scale).rounded(), height: (frame.height * scale).rounded())
        case .fill:
            size = output
        }
        return CGRect(
            x: ((output.width - size.width) / 2).rounded(.down),
            y: ((output.height - size.height) / 2).rounded(.down),
            width: size.width,
            height: size.height
        )
    }
}

/// Everything that decides how one frame is drawn.
struct TwilioVideoFrameLayout {
    /// Clockwise quarter turns needed to display the buffer upright.
    var quarterTurns: Int
    var mirror: Bool
    var resizeMode: TwilioVideoResizeMode
    var width: Int
    var height: Int
}

/// Rotates, mirrors and scales decoded frames on the GPU, so canvas tiles match the native Twilio views.
final class TwilioVideoFrameProcessor {
    private let lock = NSLock()
    // Color management is off: frames only change geometry, never color space.
    private let context = CIContext(options: [
        .workingColorSpace: NSNull(),
        .outputColorSpace: NSNull(),
        .cacheIntermediates: false
    ])
    private var pool: CVPixelBufferPool?
    private var poolWidth = 0
    private var poolHeight = 0

    /// Returns the frame laid out for the canvas, or `nil` when no output buffer is available.
    func process(_ source: CVPixelBuffer, layout: TwilioVideoFrameLayout) -> CVPixelBuffer? {
        let turns = ((layout.quarterTurns % 4) + 4) % 4
        if turns == 0, !layout.mirror,
           CVPixelBufferGetWidth(source) == layout.width, CVPixelBufferGetHeight(source) == layout.height {
            return source
        }

        lock.lock()
        defer { lock.unlock() }

        guard let output = makeOutputBuffer(width: layout.width, height: layout.height) else {
            return nil
        }

        let orientations: [CGImagePropertyOrientation] = [.up, .right, .down, .left]
        var image = Self.makeImage(from: source).oriented(orientations[turns])
        let upright = image.extent
        let bounds = CGRect(x: 0, y: 0, width: layout.width, height: layout.height)
        let target = layout.resizeMode.targetRect(frame: upright.size, output: bounds.size)

        var transform = CGAffineTransform(translationX: -upright.minX, y: -upright.minY)
        if layout.mirror {
            transform = transform
                .concatenating(CGAffineTransform(scaleX: -1, y: 1))
                .concatenating(CGAffineTransform(translationX: upright.width, y: 0))
        }
        transform = transform
            .concatenating(CGAffineTransform(scaleX: target.width / upright.width, y: target.height / upright.height))
            .concatenating(CGAffineTransform(translationX: target.minX, y: target.minY))

        // Clamp before scaling so the frame border does not blend with transparent pixels.
        image = image.clampedToExtent()
            .transformed(by: transform)
            .cropped(to: target.intersection(bounds))
            .composited(over: CIImage(color: .black).cropped(to: bounds))
        context.render(image, to: output, bounds: bounds, colorSpace: nil)
        return output
    }

    func makeBlackFrame(width: Int, height: Int) -> CVPixelBuffer? {
        lock.lock()
        defer { lock.unlock() }
        guard let output = makeOutputBuffer(width: width, height: height) else {
            return nil
        }
        let bounds = CGRect(x: 0, y: 0, width: width, height: height)
        context.render(CIImage(color: .black).cropped(to: bounds), to: output, bounds: bounds, colorSpace: nil)
        return output
    }

    /// Core Image reads planar video-range 4:2:0 buffers (software decoded tracks) as full range, which
    /// washes the picture out. Expand them to full range: luma by 255/219 and chroma by 255/224.
    private static func makeImage(from source: CVPixelBuffer) -> CIImage {
        let image = CIImage(cvPixelBuffer: source)
        guard CVPixelBufferGetPixelFormatType(source) == kCVPixelFormatType_420YpCbCr8Planar else {
            return image
        }
        let chroma: CGFloat = 255.0 / 224.0
        let luma: CGFloat = 255.0 / 219.0
        let (red, green, blue) = (0.299 * (luma - chroma), 0.587 * (luma - chroma), 0.114 * (luma - chroma))
        let bias = -16.0 / 219.0
        return image.applyingFilter("CIColorMatrix", parameters: [
            "inputRVector": CIVector(x: red + chroma, y: green, z: blue, w: 0),
            "inputGVector": CIVector(x: red, y: green + chroma, z: blue, w: 0),
            "inputBVector": CIVector(x: red, y: green, z: blue + chroma, w: 0),
            "inputBiasVector": CIVector(x: bias, y: bias, z: bias, w: 0)
        ])
    }

    private func makeOutputBuffer(width: Int, height: Int) -> CVPixelBuffer? {
        if pool == nil || poolWidth != width || poolHeight != height {
            let attributes: [CFString: Any] = [
                kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_32BGRA,
                kCVPixelBufferWidthKey: width,
                kCVPixelBufferHeightKey: height,
                kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary,
                kCVPixelBufferMetalCompatibilityKey: true
            ]
            var nextPool: CVPixelBufferPool?
            CVPixelBufferPoolCreate(kCFAllocatorDefault, nil, attributes as CFDictionary, &nextPool)
            pool = nextPool
            poolWidth = width
            poolHeight = height
        }
        guard let pool else {
            return nil
        }
        var buffer: CVPixelBuffer?
        CVPixelBufferPoolCreatePixelBuffer(kCFAllocatorDefault, pool, &buffer)
        return buffer
    }
}
