import CoreMedia
import Foundation
import QuartzCore
import TwilioVideo

#if canImport(CapgoNativeSurfaceCore)
import CapgoNativeSurfaceCore
#elseif canImport(CapgoCapacitorNativeSurface)
import CapgoCapacitorNativeSurface
#endif

#if canImport(CapgoNativeSurfaceCore) || canImport(CapgoCapacitorNativeSurface)

/// The part of Twilio's `VideoTrack` the producer needs, so attachment can be tested without a live room.
protocol TwilioVideoRenderableTrack: AnyObject {
    func addRenderer(_ renderer: VideoRenderer)
    func removeRenderer(_ renderer: VideoRenderer)
}

extension VideoTrack: TwilioVideoRenderableTrack {}

/// One renderer per attachment. Twilio frames do not name their track, so this identity is what tells
/// a late frame of a previous track apart from a frame of the current one.
private final class TwilioVideoTrackAttachment: NSObject, VideoRenderer {
    weak var track: TwilioVideoRenderableTrack?
    private weak var producer: TwilioVideoSurfaceProducer?

    init(track: TwilioVideoRenderableTrack, producer: TwilioVideoSurfaceProducer) {
        self.track = track
        self.producer = producer
    }

    func renderFrame(_ frame: VideoFrame) {
        producer?.renderFrame(frame, from: self)
    }

    func updateVideoSize(_ videoSize: CMVideoDimensions, orientation: VideoOrientation) {
        // Size and orientation are read from every rendered frame.
    }
}

/// Mode A GPU-to-Canvas producer (`twilio-video`) for `@capgo/capacitor-native-surface`.
/// Renders a Twilio video track, applies the frame orientation, mirror and resize options, and pushes
/// each `CVPixelBuffer` into `NativeSurfaceSink` for hardware H.264 -> WebCodecs `<canvas>` compositing.
public final class TwilioVideoSurfaceProducer: NSObject, NativeSurfaceProducer {
    typealias TrackResolver = (_ trackType: String, _ participantSid: String?) -> TwilioVideoRenderableTrack?

    public let producerType = "twilio-video"
    public var allowsDynamicBufferSize: Bool { true }

    /// Serializes start, stop, selector updates and the whole attachment transition, so two tracks can never
    /// render at once. Always taken before `stateLock`, and never taken while rendering a frame.
    private let transitionLock = NSLock()
    /// Guards the fields below. Only held briefly, so the frame callback never waits for a transition.
    private let stateLock = NSLock()
    /// Makes "still current?" and the submission one step, so an old frame cannot follow the clearing frame.
    /// Taken before `stateLock`, and never together with `transitionLock`.
    private let submitLock = NSLock()
    private let resolveTrack: TrackResolver
    private weak var sink: NativeSurfaceSink?
    private var attachment: TwilioVideoTrackAttachment?
    private var bridgeObserverId: UUID?
    private var trackType = "remote"
    private var participantSid: String?
    /// `nil` means "use the default for the current track type".
    private var mirrorOverride: Bool?
    private var resizeMode = TwilioVideoResizeMode.cover
    private var outputWidth = 0
    private var outputHeight = 0
    private let frameProcessor = TwilioVideoFrameProcessor()
    private var isStopped = true
    private var videoWidth = 0
    private var videoHeight = 0

    override public convenience init() {
        self.init { trackType, participantSid in
            TwilioVideoSurfaceBridge.shared.resolveTrack(trackType: trackType, participantSid: participantSid)
        }
    }

    init(resolveTrack: @escaping TrackResolver) {
        self.resolveTrack = resolveTrack
        super.init()
    }

    public func start(config: NativeSurfaceConfig, sink: NativeSurfaceSink) throws {
        let resolvedType = TwilioVideoSurfaceBridge.normalizeTrackType(config.options["trackType"])
        let resolvedSid = TwilioVideoSurfaceBridge.normalizeParticipantSid(config.options["participantSid"])

        performTransition {
            stopLocked()

            let observerId = TwilioVideoSurfaceBridge.shared.addObserver { [weak self] in
                self?.performTransition {}
            }

            stateLock.lock()
            self.sink = sink
            self.trackType = resolvedType
            self.participantSid = resolvedSid
            self.mirrorOverride = TwilioVideoSurfaceBridge.parseMirrorOverride(config.options["mirror"])
            self.resizeMode = TwilioVideoResizeMode(option: config.options["resizeMode"] ?? config.options["scaleType"])
            self.outputWidth = config.width
            self.outputHeight = config.height
            self.isStopped = false
            self.bridgeObserverId = observerId
            stateLock.unlock()
        }
    }

    public func stop() {
        transitionLock.lock()
        defer { transitionLock.unlock() }
        stopLocked()
    }

    public func resize(width: Int, height: Int) {
        stateLock.lock()
        outputWidth = width
        outputHeight = height
        stateLock.unlock()
    }

    public func handleCommand(_ command: String, payload: [String: String]) -> [String: Any]? {
        switch command {
        case "setTrack", "switchTrack":
            return handleSetTrackCommand(payload: payload)
        case "getState":
            return currentStatePayload()
        case "requestKeyFrame":
            activeSink()?.requestKeyFrame()
            return ["ok": true]
        default:
            return nil
        }
    }

    // MARK: - Frame Rendering

    fileprivate func renderFrame(_ frame: VideoFrame, from source: TwilioVideoTrackAttachment) {
        // VideoOrientation counts the clockwise quarter turns needed to display the frame upright.
        let quarterTurns = Int(frame.orientation.rawValue)
        let isRotated = quarterTurns % 2 == 1

        stateLock.lock()
        guard attachment === source, let currentSink = sink else {
            stateLock.unlock()
            return
        }
        videoWidth = isRotated ? frame.height : frame.width
        videoHeight = isRotated ? frame.width : frame.height
        let layout = TwilioVideoFrameLayout(
            quarterTurns: quarterTurns,
            mirror: TwilioVideoSurfaceBridge.resolveMirror(mirrorOverride, trackType: trackType),
            resizeMode: resizeMode,
            width: outputWidth,
            height: outputHeight
        )
        stateLock.unlock()

        // The track may have been replaced while the frame was processed.
        guard let output = frameProcessor.process(frame.imageBuffer, layout: layout) else {
            return
        }
        submitLock.lock()
        defer { submitLock.unlock() }
        guard isCurrent(source) else {
            return
        }
        currentSink.pushPixelBuffer(output, presentationTimeMs: CACurrentMediaTime() * 1000.0)
    }

    /// The canvas keeps its last picture until a new frame arrives, so clear it when no track is left.
    private func submitBlackIfDetached() {
        submitLock.lock()
        defer { submitLock.unlock() }

        stateLock.lock()
        let currentSink = attachment == nil ? sink : nil
        let width = outputWidth
        let height = outputHeight
        stateLock.unlock()

        guard let currentSink, let output = frameProcessor.makeBlackFrame(width: width, height: height) else {
            return
        }
        currentSink.pushPixelBuffer(output, presentationTimeMs: CACurrentMediaTime() * 1000.0)
    }

    private func isCurrent(_ source: TwilioVideoTrackAttachment) -> Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return attachment === source
    }

    // MARK: - Track Attachment

    private func handleSetTrackCommand(payload: [String: String]) -> [String: Any] {
        performTransition {
            stateLock.lock()
            if let requestedType = payload["trackType"], !requestedType.isEmpty {
                trackType = TwilioVideoSurfaceBridge.normalizeTrackType(requestedType)
            }
            if payload.keys.contains("participantSid") {
                participantSid = TwilioVideoSurfaceBridge.normalizeParticipantSid(payload["participantSid"])
            }
            if payload.keys.contains("mirror") {
                mirrorOverride = TwilioVideoSurfaceBridge.parseMirrorOverride(payload["mirror"])
            }
            if payload.keys.contains("resizeMode") {
                resizeMode = TwilioVideoResizeMode(option: payload["resizeMode"])
            }
            stateLock.unlock()
        }
        return currentStatePayload()
    }

    private func currentStatePayload() -> [String: Any] {
        stateLock.lock()
        let currentType = trackType
        let currentSid = participantSid ?? ""
        let attached = attachment?.track != nil
        let width = videoWidth
        let height = videoHeight
        stateLock.unlock()

        return [
            "trackType": currentType,
            "participantSid": currentSid,
            "attached": attached,
            "width": width,
            "height": height
        ]
    }

    private func activeSink() -> NativeSurfaceSink? {
        stateLock.lock()
        defer { stateLock.unlock() }
        return sink
    }

    /// Runs `update` and moves the renderer to the track it selects as one uninterruptible step.
    private func performTransition(_ update: () -> Void) {
        transitionLock.lock()
        update()
        let didChange = reattachTrackLocked()
        transitionLock.unlock()

        if didChange {
            activeSink()?.requestKeyFrame()
            submitBlackIfDetached()
        }
    }

    /// Requires `transitionLock`. Returns whether the attachment changed.
    private func reattachTrackLocked() -> Bool {
        stateLock.lock()
        let stopped = isStopped
        let targetType = trackType
        let targetSid = participantSid
        let previous = attachment
        stateLock.unlock()

        if stopped {
            return false
        }

        let nextTrack = resolveTrack(targetType, targetSid)
        // An attachment whose track was deallocated still has to be cleared.
        let isUnchanged = nextTrack == nil ? previous == nil : previous?.track === nextTrack
        if isUnchanged {
            return false
        }

        let next = nextTrack.map { TwilioVideoTrackAttachment(track: $0, producer: self) }
        replaceAttachmentLocked(with: next)
        if let next {
            nextTrack?.addRenderer(next)
        }
        return true
    }

    /// Requires `transitionLock`.
    private func stopLocked() {
        stateLock.lock()
        isStopped = true
        sink = nil
        let observerId = bridgeObserverId
        bridgeObserverId = nil
        stateLock.unlock()

        if let observerId {
            TwilioVideoSurfaceBridge.shared.removeObserver(observerId)
        }
        replaceAttachmentLocked(with: nil)
    }

    /// Requires `transitionLock`. Frames of the previous attachment are ignored from here on.
    private func replaceAttachmentLocked(with next: TwilioVideoTrackAttachment?) {
        stateLock.lock()
        let previous = attachment
        attachment = next
        videoWidth = 0
        videoHeight = 0
        stateLock.unlock()

        if let previous {
            previous.track?.removeRenderer(previous)
        }
    }
}

#endif
