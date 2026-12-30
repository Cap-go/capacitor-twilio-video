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

/// Mode A GPU-to-Canvas producer (`twilio-video`) for `@capgo/capacitor-native-surface`.
/// Implements Twilio's `VideoRenderer`, applies the frame orientation, mirror and resize options, and pushes
/// each `CVPixelBuffer` into `NativeSurfaceSink` for hardware H.264 -> WebCodecs `<canvas>` compositing.
public final class TwilioVideoSurfaceProducer: NSObject, NativeSurfaceProducer, VideoRenderer {
    public let producerType = "twilio-video"
    public var allowsDynamicBufferSize: Bool { true }

    private let stateLock = NSLock()
    private weak var sink: NativeSurfaceSink?
    private weak var attachedTrack: VideoTrack?
    private var bridgeObserverId: UUID?
    private var trackType = "remote"
    private var participantSid: String?
    /// `nil` means "use the default for the current track type".
    private var mirrorOverride: Bool?
    private var resizeMode = TwilioVideoResizeMode.cover
    private var outputWidth = 0
    private var outputHeight = 0
    private let frameProcessor = TwilioVideoFrameProcessor()
    private var isStopped = false
    private var videoWidth = 0
    private var videoHeight = 0

    override public init() {
        super.init()
    }

    public func start(config: NativeSurfaceConfig, sink: NativeSurfaceSink) throws {
        stop()

        let resolvedType = TwilioVideoSurfaceBridge.normalizeTrackType(config.options["trackType"])
        let resolvedSid = TwilioVideoSurfaceBridge.normalizeParticipantSid(config.options["participantSid"])

        let observerId = TwilioVideoSurfaceBridge.shared.addObserver { [weak self] in
            self?.reattachTrack()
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

        reattachTrack()
    }

    public func stop() {
        stateLock.lock()
        isStopped = true
        sink = nil
        let previousTrack = attachedTrack
        attachedTrack = nil
        let observerId = bridgeObserverId
        bridgeObserverId = nil
        stateLock.unlock()

        if let observerId {
            TwilioVideoSurfaceBridge.shared.removeObserver(observerId)
        }
        previousTrack?.removeRenderer(self)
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

    // MARK: - VideoRenderer

    public func renderFrame(_ frame: VideoFrame) {
        // VideoOrientation counts the clockwise quarter turns needed to display the frame upright.
        let quarterTurns = Int(frame.orientation.rawValue)
        let isRotated = quarterTurns % 2 == 1

        stateLock.lock()
        let stopped = isStopped
        let currentSink = sink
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

        guard !stopped, let currentSink,
              let output = frameProcessor.process(frame.imageBuffer, layout: layout) else {
            return
        }

        currentSink.pushPixelBuffer(output, presentationTimeMs: CACurrentMediaTime() * 1000.0)
    }

    public func updateVideoSize(_ videoSize: CMVideoDimensions, orientation: VideoOrientation) {
        // Size and orientation are read from every frame in `renderFrame(_:)`.
    }

    public func invalidateRenderer() {
        // Attachment is tracked by `reattachTrack()` and `stop()`. Twilio also calls this while a stale
        // track is being removed, which must not clear the newly attached one.
    }

    // MARK: - Track Attachment

    private func handleSetTrackCommand(payload: [String: String]) -> [String: Any] {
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

        reattachTrack()
        return currentStatePayload()
    }

    private func currentStatePayload() -> [String: Any] {
        stateLock.lock()
        let currentType = trackType
        let currentSid = participantSid ?? ""
        let attached = attachedTrack != nil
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

    private func reattachTrack() {
        stateLock.lock()
        if isStopped {
            stateLock.unlock()
            return
        }
        let targetType = trackType
        let targetSid = participantSid
        let previousTrack = attachedTrack
        stateLock.unlock()

        let nextTrack = TwilioVideoSurfaceBridge.shared.resolveTrack(
            trackType: targetType,
            participantSid: targetSid
        )

        if previousTrack === nextTrack {
            return
        }

        previousTrack?.removeRenderer(self)

        stateLock.lock()
        if isStopped {
            attachedTrack = nil
            stateLock.unlock()
            return
        }
        attachedTrack = nextTrack
        let currentSink = sink
        stateLock.unlock()

        if let nextTrack {
            nextTrack.addRenderer(self)

            // stop() or another track change may have run before addRenderer: drop the stale registration.
            stateLock.lock()
            let isStale = isStopped || attachedTrack !== nextTrack
            stateLock.unlock()
            if isStale {
                nextTrack.removeRenderer(self)
                return
            }
        }
        currentSink?.requestKeyFrame()
    }
}

#endif
