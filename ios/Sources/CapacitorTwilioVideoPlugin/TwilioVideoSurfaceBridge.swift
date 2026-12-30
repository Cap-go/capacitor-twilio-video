import Foundation
import TwilioVideo

/// Thread-safe shared track registry bridging active Twilio Video room tracks
/// to `@capgo/capacitor-native-surface` Mode A producers (`twilio-video`)
/// and Mode B native views (`twilio-video-view`).
final class TwilioVideoSurfaceBridge {
    static let shared = TwilioVideoSurfaceBridge()

    private struct RemoteTrackEntry {
        let sid: String?
        let identity: String
        let track: RemoteVideoTrack
    }

    private let lock = NSLock()
    private var localTrack: LocalVideoTrack?
    private var remoteEntries: [RemoteTrackEntry] = []
    private var observers: [UUID: () -> Void] = [:]

    private init() {}

    func updateLocalTrack(_ track: LocalVideoTrack?) {
        lock.lock()
        let changed = localTrack !== track
        localTrack = track
        let handlers = changed ? Array(observers.values) : []
        lock.unlock()

        for handler in handlers {
            handler()
        }
    }

    func syncRemoteTracks(from room: Room?) {
        var nextEntries: [RemoteTrackEntry] = []
        if let room {
            for participant in room.remoteParticipants {
                for publication in participant.remoteVideoTracks {
                    if publication.isTrackSubscribed, let remoteTrack = publication.remoteTrack {
                        nextEntries.append(
                            RemoteTrackEntry(
                                sid: participant.sid,
                                identity: participant.identity,
                                track: remoteTrack
                            )
                        )
                        break
                    }
                }
            }
        }

        lock.lock()
        remoteEntries = nextEntries
        let handlers = Array(observers.values)
        lock.unlock()

        for handler in handlers {
            handler()
        }
    }

    func clearAllTracks() {
        lock.lock()
        localTrack = nil
        remoteEntries.removeAll()
        let handlers = Array(observers.values)
        lock.unlock()

        for handler in handlers {
            handler()
        }
    }

    func resolveTrack(trackType: String, participantSid: String?) -> VideoTrack? {
        let normalizedType = Self.normalizeTrackType(trackType)
        let normalizedSid = Self.normalizeParticipantSid(participantSid)

        lock.lock()
        defer { lock.unlock() }

        if normalizedType == "local" {
            guard let track = localTrack, track.isEnabled else {
                return nil
            }
            return track
        }

        if let targetSid = normalizedSid {
            if let exactSid = remoteEntries.first(where: { $0.sid == targetSid }) {
                return exactSid.track
            }
            if let byIdentity = remoteEntries.first(where: { $0.identity == targetSid }) {
                return byIdentity.track
            }
            return nil
        }

        return remoteEntries.first?.track
    }

    @discardableResult
    func addObserver(_ handler: @escaping () -> Void) -> UUID {
        let id = UUID()
        lock.lock()
        observers[id] = handler
        lock.unlock()
        return id
    }

    func removeObserver(_ id: UUID) {
        lock.lock()
        observers.removeValue(forKey: id)
        lock.unlock()
    }

    static func normalizeTrackType(_ raw: String?) -> String {
        let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
        return trimmed == "local" ? "local" : "remote"
    }

    static func normalizeParticipantSid(_ raw: String?) -> String? {
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else {
            return nil
        }
        return trimmed
    }

    /// Returns the explicit mirror choice, or `nil` when the track type default applies.
    static func parseMirrorOverride(_ raw: String?) -> Bool? {
        guard let normalized = raw?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
              !normalized.isEmpty else {
            return nil
        }
        return normalized == "true" || normalized == "1" || normalized == "yes"
    }

    /// Local tracks are mirrored and remote tracks are not, unless the caller chose explicitly.
    static func resolveMirror(_ override: Bool?, trackType: String) -> Bool {
        override ?? (trackType == "local")
    }
}
