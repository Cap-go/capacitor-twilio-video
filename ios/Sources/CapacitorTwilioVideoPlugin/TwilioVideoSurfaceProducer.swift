import CoreMedia
import CoreVideo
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
/// Implements Twilio's `VideoRenderer` and pushes each incoming `CVPixelBuffer` directly
/// into `NativeSurfaceSink` for hardware H.264 -> WebCodecs `<canvas>` compositing.
public final class TwilioVideoSurfaceProducer: NSObject, NativeSurfaceProducer, VideoRenderer {
    public let producerType = "twilio-video"
    public var allowsDynamicBufferSize: Bool { true }

    private let stateLock = NSLock()
    private weak var sink: NativeSurfaceSink?
    private weak var attachedTrack: VideoTrack?
    private var bridgeObserverId: UUID?
    private var trackType = "remote"
    private var participantSid: String?
    private var isStopped = false
    private var videoWidth: Int32 = 0
    private var videoHeight: Int32 = 0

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
        stateLock.lock()
        let stopped = isStopped
        let currentSink = sink
        stateLock.unlock()

        guard !stopped, let currentSink else {
            return
        }

        currentSink.pushPixelBuffer(frame.imageBuffer, presentationTimeMs: CACurrentMediaTime() * 1000.0)
    }

    public func updateVideoSize(_ videoSize: CMVideoDimensions, orientation: VideoOrientation) {
        _ = orientation
        stateLock.lock()
        videoWidth = videoSize.width
        videoHeight = videoSize.height
        stateLock.unlock()
    }

    public func invalidateRenderer() {
        stateLock.lock()
        attachedTrack = nil
        stateLock.unlock()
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
        stateLock.unlock()

        reattachTrack()
        return currentStatePayload()
    }

    private func currentStatePayload() -> [String: Any] {
        stateLock.lock()
        let currentType = trackType
        let currentSid = participantSid ?? ""
        let attached = attachedTrack != nil
        let width = Int(videoWidth)
        let height = Int(videoHeight)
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

        nextTrack?.addRenderer(self)
        currentSink?.requestKeyFrame()
    }
}

#endif
