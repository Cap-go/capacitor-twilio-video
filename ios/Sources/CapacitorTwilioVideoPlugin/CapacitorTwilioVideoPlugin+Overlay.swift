import AVFoundation
import Capacitor
import Foundation
import TwilioVideo
import UIKit

extension CapacitorTwilioVideoPlugin {
    func isMicrophonePermissionGranted() -> Bool {
        if #available(iOS 17.0, *) {
            return AVAudioApplication.shared.recordPermission == .granted
        }
        return AVAudioSession.sharedInstance().recordPermission == .granted
    }

    func requestMicrophonePermission(completion: @escaping (Bool) -> Void) {
        if #available(iOS 17.0, *) {
            AVAudioApplication.requestRecordPermission { granted in
                DispatchQueue.main.async {
                    completion(granted)
                }
            }
            return
        }
        AVAudioSession.sharedInstance().requestRecordPermission { granted in
            DispatchQueue.main.async {
                completion(granted)
            }
        }
    }

    func configureAudioSessionForVideoCall() throws {
        let audioSession = AVAudioSession.sharedInstance()
        try audioSession.setCategory(.playAndRecord, mode: .videoChat, options: [.defaultToSpeaker, .allowBluetooth])
        try audioSession.setActive(true)
    }

    func clearRemoteParticipantDelegates(in room: Room) {
        for participant in room.remoteParticipants {
            participant.delegate = nil
        }
    }

    func disconnectCurrentRoom() {
        implementation.currentRoom?.disconnect()
        implementation.updateRoom(nil)
        implementation.setState("disconnected")
        implementation.endRoomMediaCapture()
        TwilioVideoSurfaceBridge.shared.clearAllTracks()
        teardownCallUI()
    }

    func syncLocalTrackToSurfaceBridge() {
        let localTrack = implementation.localVideoTrack
        if let localTrack, localTrack.isEnabled {
            TwilioVideoSurfaceBridge.shared.updateLocalTrack(localTrack)
        } else {
            TwilioVideoSurfaceBridge.shared.updateLocalTrack(nil)
        }
    }

    func onMain(_ work: () -> Void) {
        if Thread.isMainThread {
            work()
            return
        }
        DispatchQueue.main.sync(execute: work)
    }

    func installCallOverlayIfNeeded() {
        onMain {
            guard callOverlayView == nil else {
                return
            }
            guard let rootView = bridge?.viewController?.view else {
                return
            }

            let overlay = TwilioCallOverlayView()
            overlay.translatesAutoresizingMaskIntoConstraints = false
            overlay.onToggleMicrophone = { [weak self] in
                self?.toggleMicrophoneFromOverlay()
            }
            overlay.onToggleCamera = { [weak self] in
                self?.toggleCameraFromOverlay()
            }
            overlay.onLeave = { [weak self] in
                self?.disconnectCurrentRoom()
            }

            rootView.addSubview(overlay)
            NSLayoutConstraint.activate([
                overlay.topAnchor.constraint(equalTo: rootView.topAnchor),
                overlay.bottomAnchor.constraint(equalTo: rootView.bottomAnchor),
                overlay.leadingAnchor.constraint(equalTo: rootView.leadingAnchor),
                overlay.trailingAnchor.constraint(equalTo: rootView.trailingAnchor)
            ])

            callOverlayView = overlay
            setWebViewTransparent(true)
        }
    }

    func teardownCallUI() {
        onMain {
            detachLocalRenderer()
            detachRemoteRenderer()
            callOverlayView?.removeFromSuperview()
            callOverlayView = nil
            setWebViewTransparent(false)
        }
    }

    func setWebViewTransparent(_ transparent: Bool) {
        onMain {
            guard let webView = bridge?.webView else {
                return
            }

            if transparent {
                if webViewOriginalIsOpaque == nil {
                    webViewOriginalIsOpaque = webView.isOpaque
                }
                if webViewOriginalBackgroundColor == nil {
                    webViewOriginalBackgroundColor = webView.backgroundColor
                }
                if webViewOriginalScrollBackgroundColor == nil {
                    webViewOriginalScrollBackgroundColor = webView.scrollView.backgroundColor
                }
                webView.isOpaque = false
                webView.backgroundColor = .clear
                webView.scrollView.backgroundColor = .clear
                return
            }

            if let originalIsOpaque = webViewOriginalIsOpaque {
                webView.isOpaque = originalIsOpaque
            }
            if let originalBackground = webViewOriginalBackgroundColor {
                webView.backgroundColor = originalBackground
            }
            if let originalScrollBackground = webViewOriginalScrollBackgroundColor {
                webView.scrollView.backgroundColor = originalScrollBackground
            }
            webViewOriginalIsOpaque = nil
            webViewOriginalBackgroundColor = nil
            webViewOriginalScrollBackgroundColor = nil
        }
    }

    func toggleMicrophoneFromOverlay() {
        let nextEnabled = !(implementation.localAudioTrack?.isEnabled ?? false)
        implementation.setMicrophoneEnabled(nextEnabled)

        if let room = implementation.currentRoom,
           let participant = room.localParticipant,
           let track = implementation.localAudioTrack {
            if nextEnabled {
                _ = participant.publishAudioTrack(track)
            } else {
                participant.unpublishAudioTrack(track)
            }
        }
        updateCallOverlayState()
    }

    func toggleCameraFromOverlay() {
        let nextEnabled = !(implementation.localVideoTrack?.isEnabled ?? false)
        if nextEnabled, AVCaptureDevice.authorizationStatus(for: .video) != .authorized {
            updateCallOverlayState()
            return
        }
        implementation.setCameraEnabled(nextEnabled)

        if let room = implementation.currentRoom,
           let participant = room.localParticipant,
           let track = implementation.localVideoTrack {
            if nextEnabled {
                _ = participant.publishVideoTrack(track)
            } else {
                participant.unpublishVideoTrack(track)
            }
        }

        attachLocalRendererIfAvailable()
        syncLocalTrackToSurfaceBridge()
        updateCallOverlayState()
    }

    func updateCallOverlayState() {
        onMain {
            callOverlayView?.setControls(
                microphoneEnabled: implementation.localAudioTrack?.isEnabled ?? false,
                cameraEnabled: implementation.localVideoTrack?.isEnabled ?? false,
                participantCount: implementation.currentRoom?.remoteParticipants.count ?? 0,
                state: implementation.state
            )
        }
    }

    func attachLocalRendererIfAvailable() {
        onMain {
            guard let overlay = callOverlayView else {
                return
            }

            let videoEnabled = implementation.localVideoTrack?.isEnabled ?? false
            guard videoEnabled, let localTrack = implementation.localVideoTrack else {
                detachLocalRenderer()
                overlay.showLocalVideo(false)
                return
            }

            if renderedLocalTrack !== localTrack {
                renderedLocalTrack?.removeRenderer(overlay.localVideoView)
                localTrack.addRenderer(overlay.localVideoView)
                renderedLocalTrack = localTrack
            }
            overlay.showLocalVideo(true)
        }
    }

    func attachRemoteRendererIfAvailable() {
        onMain {
            guard let overlay = callOverlayView else {
                return
            }

            guard let room = implementation.currentRoom else {
                detachRemoteRenderer()
                overlay.showRemoteVideo(false)
                return
            }

            for participant in room.remoteParticipants {
                for publication in participant.remoteVideoTracks {
                    if publication.isTrackSubscribed, let remoteTrack = publication.remoteTrack {
                        if renderedRemoteTrack !== remoteTrack {
                            renderedRemoteTrack?.removeRenderer(overlay.remoteVideoView)
                            remoteTrack.addRenderer(overlay.remoteVideoView)
                            renderedRemoteTrack = remoteTrack
                        }
                        overlay.showRemoteVideo(true)
                        return
                    }
                }
            }

            detachRemoteRenderer()
            overlay.showRemoteVideo(false)
        }
    }

    func detachLocalRenderer() {
        onMain {
            guard let overlay = callOverlayView else {
                renderedLocalTrack = nil
                return
            }
            renderedLocalTrack?.removeRenderer(overlay.localVideoView)
            renderedLocalTrack = nil
            overlay.showLocalVideo(false)
        }
    }

    func detachRemoteRenderer() {
        onMain {
            guard let overlay = callOverlayView else {
                renderedRemoteTrack = nil
                return
            }
            renderedRemoteTrack?.removeRenderer(overlay.remoteVideoView)
            renderedRemoteTrack = nil
            overlay.showRemoteVideo(false)
        }
    }
}
