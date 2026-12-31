import Foundation
import TwilioVideo
import UIKit

#if canImport(CapgoNativeSurfaceCore)
import CapgoNativeSurfaceCore
#elseif canImport(CapgoCapacitorNativeSurface)
import CapgoCapacitorNativeSurface
#endif

#if canImport(CapgoNativeSurfaceCore) || canImport(CapgoCapacitorNativeSurface)

/// Mode B `NativeViewProvider` (`twilio-video-view`) hosting a genuine Twilio `VideoView`
/// inside `@capgo/capacitor-native-surface`'s same-layer / overlay / underlay view host.
public final class TwilioVideoViewProvider: NativeViewProvider {
    public static let shared = TwilioVideoViewProvider()

    public let viewType = "twilio-video-view"

    private final class MountedEntry {
        let videoView: VideoView
        var trackType: String
        var participantSid: String?
        weak var attachedTrack: VideoTrack?
        var observerId: UUID?

        init(videoView: VideoView, trackType: String, participantSid: String?) {
            self.videoView = videoView
            self.trackType = trackType
            self.participantSid = participantSid
        }
    }

    @MainActor private var entries: [String: MountedEntry] = [:]

    private init() {}

    @MainActor
    public func createView(surfaceId: String, options: [String: String]) -> UIView {
        if let existing = entries.removeValue(forKey: surfaceId) {
            cleanupEntry(existing)
        }

        let trackType = TwilioVideoSurfaceBridge.normalizeTrackType(options["trackType"])
        let participantSid = TwilioVideoSurfaceBridge.normalizeParticipantSid(options["participantSid"])

        let videoView = VideoView(frame: .zero)
        videoView.backgroundColor = .black
        videoView.clipsToBounds = true
        videoView.contentMode = Self.parseContentMode(options["resizeMode"] ?? options["scaleType"])
        videoView.shouldMirror = TwilioVideoSurfaceBridge.resolveMirror(
            TwilioVideoSurfaceBridge.parseMirrorOverride(options["mirror"]),
            trackType: trackType
        )

        let entry = MountedEntry(
            videoView: videoView,
            trackType: trackType,
            participantSid: participantSid
        )

        entry.observerId = TwilioVideoSurfaceBridge.shared.addObserver { [weak self] in
            DispatchQueue.main.async {
                self?.syncEntry(surfaceId: surfaceId)
            }
        }

        entries[surfaceId] = entry
        syncEntry(surfaceId: surfaceId)
        return videoView
    }

    @MainActor
    public func destroyView(surfaceId: String, view: UIView) {
        if let entry = entries.removeValue(forKey: surfaceId) {
            cleanupEntry(entry)
        } else if let videoView = view as? VideoView {
            videoView.removeFromSuperview()
        }
    }

    /// Live attachment state of a mounted view.
    @MainActor
    func state(surfaceId: String) -> [String: Any] {
        guard let entry = entries[surfaceId] else {
            return ["attached": false, "width": 0, "height": 0]
        }
        let attached = entry.attachedTrack != nil
        let size = entry.videoView.videoDimensions
        let isRotated = entry.videoView.videoOrientation.rawValue % 2 == 1
        return [
            "attached": attached,
            "trackType": entry.trackType,
            "participantSid": entry.participantSid ?? "",
            "width": attached ? Int(isRotated ? size.height : size.width) : 0,
            "height": attached ? Int(isRotated ? size.width : size.height) : 0
        ]
    }

    @MainActor
    private func syncEntry(surfaceId: String) {
        guard let entry = entries[surfaceId] else {
            return
        }

        let nextTrack = TwilioVideoSurfaceBridge.shared.resolveTrack(
            trackType: entry.trackType,
            participantSid: entry.participantSid
        )

        if entry.attachedTrack === nextTrack {
            return
        }

        entry.attachedTrack?.removeRenderer(entry.videoView)
        entry.attachedTrack = nextTrack
        nextTrack?.addRenderer(entry.videoView)
    }

    @MainActor
    private func cleanupEntry(_ entry: MountedEntry) {
        if let observerId = entry.observerId {
            TwilioVideoSurfaceBridge.shared.removeObserver(observerId)
            entry.observerId = nil
        }
        entry.attachedTrack?.removeRenderer(entry.videoView)
        entry.attachedTrack = nil
    }

    private static func parseContentMode(_ raw: String?) -> UIView.ContentMode {
        switch TwilioVideoResizeMode(option: raw) {
        case .contain:
            return .scaleAspectFit
        case .fill:
            return .scaleToFill
        case .cover:
            return .scaleAspectFill
        }
    }
}

#endif
