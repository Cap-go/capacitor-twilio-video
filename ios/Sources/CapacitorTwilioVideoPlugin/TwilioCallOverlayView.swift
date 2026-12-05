import TwilioVideo
import UIKit

final class TwilioCallOverlayView: UIView {
    /// Widest the status line and call controls grow on large (unfolded / landscape) screens.
    static let maxControlsWidth: CGFloat = 560
    static let horizontalMargin: CGFloat = 16

    let remoteVideoView = VideoView()
    let localVideoView = VideoView()

    var onToggleMicrophone: (() -> Void)?
    var onToggleCamera: (() -> Void)?
    var onLeave: (() -> Void)?

    private let remotePlaceholderLabel = UILabel()
    private let statusLabel = UILabel()
    private let micButton = UIButton(type: .system)
    private let cameraButton = UIButton(type: .system)
    private let leaveButton = UIButton(type: .system)

    override init(frame: CGRect) {
        super.init(frame: frame)
        setupUI()
    }

    required init?(coder: NSCoder) {
        super.init(coder: coder)
        setupUI()
    }

    func setControls(microphoneEnabled: Bool, cameraEnabled: Bool, participantCount: Int, state: String) {
        micButton.setTitle(microphoneEnabled ? "Mute" : "Unmute", for: .normal)
        cameraButton.setTitle(cameraEnabled ? "Camera Off" : "Camera On", for: .normal)

        let remoteCount = max(participantCount, 0)
        let stateLabel = state.capitalized
        statusLabel.text = "\(stateLabel) • Remote participants: \(remoteCount)"
    }

    func showLocalVideo(_ visible: Bool) {
        localVideoView.isHidden = !visible
    }

    func showRemoteVideo(_ visible: Bool) {
        remoteVideoView.isHidden = !visible
        remotePlaceholderLabel.isHidden = visible
    }

    private func setupUI() {
        backgroundColor = .black

        remoteVideoView.translatesAutoresizingMaskIntoConstraints = false
        remoteVideoView.contentMode = .scaleAspectFill
        remoteVideoView.backgroundColor = UIColor.black.withAlphaComponent(0.7)

        remotePlaceholderLabel.translatesAutoresizingMaskIntoConstraints = false
        remotePlaceholderLabel.text = "Waiting for remote video..."
        remotePlaceholderLabel.textColor = .white
        remotePlaceholderLabel.font = .systemFont(ofSize: 16, weight: .medium)
        remotePlaceholderLabel.textAlignment = .center
        remotePlaceholderLabel.numberOfLines = 0

        localVideoView.translatesAutoresizingMaskIntoConstraints = false
        localVideoView.contentMode = .scaleAspectFill
        localVideoView.backgroundColor = UIColor.darkGray.withAlphaComponent(0.9)
        localVideoView.layer.cornerRadius = 12
        localVideoView.layer.masksToBounds = true

        statusLabel.translatesAutoresizingMaskIntoConstraints = false
        statusLabel.textColor = .white
        statusLabel.font = .systemFont(ofSize: 14, weight: .semibold)
        statusLabel.numberOfLines = 2

        micButton.translatesAutoresizingMaskIntoConstraints = false
        cameraButton.translatesAutoresizingMaskIntoConstraints = false
        leaveButton.translatesAutoresizingMaskIntoConstraints = false

        configureControlButton(micButton)
        configureControlButton(cameraButton)
        configureControlButton(leaveButton, background: .systemRed)
        leaveButton.setTitle("Leave", for: .normal)

        micButton.addTarget(self, action: #selector(didTapMic), for: .touchUpInside)
        cameraButton.addTarget(self, action: #selector(didTapCamera), for: .touchUpInside)
        leaveButton.addTarget(self, action: #selector(didTapLeave), for: .touchUpInside)

        let controlsStack = UIStackView(arrangedSubviews: [micButton, cameraButton, leaveButton])
        controlsStack.translatesAutoresizingMaskIntoConstraints = false
        controlsStack.axis = .horizontal
        controlsStack.alignment = .fill
        controlsStack.distribution = .fillEqually
        controlsStack.spacing = 12

        addSubview(remoteVideoView)
        addSubview(remotePlaceholderLabel)
        addSubview(localVideoView)
        addSubview(statusLabel)
        addSubview(controlsStack)

        activateLayoutConstraints(controlsStack: controlsStack)

        showLocalVideo(false)
        showRemoteVideo(false)
        setControls(microphoneEnabled: false, cameraEnabled: false, participantCount: 0, state: "idle")
    }

    private func activateLayoutConstraints(controlsStack: UIStackView) {
        // Pin chrome to the safe area (not the raw edges) so it never sits under the notch,
        // Dynamic Island, a foldable's cover-screen camera hole or the home indicator, and
        // cap the controls width so they stay usable on wide unfolded / landscape screens.
        // Auto Layout re-resolves these on every fold, unfold or rotation.
        let safeArea = safeAreaLayoutGuide
        let maxControlsWidth = TwilioCallOverlayView.maxControlsWidth
        let fullWidthControls = controlsStack.widthAnchor.constraint(
            equalTo: safeArea.widthAnchor,
            constant: -2 * TwilioCallOverlayView.horizontalMargin
        )
        fullWidthControls.priority = .defaultHigh

        NSLayoutConstraint.activate([
            remoteVideoView.topAnchor.constraint(equalTo: topAnchor),
            remoteVideoView.bottomAnchor.constraint(equalTo: bottomAnchor),
            remoteVideoView.leadingAnchor.constraint(equalTo: leadingAnchor),
            remoteVideoView.trailingAnchor.constraint(equalTo: trailingAnchor),

            remotePlaceholderLabel.centerXAnchor.constraint(equalTo: safeArea.centerXAnchor),
            remotePlaceholderLabel.centerYAnchor.constraint(equalTo: safeArea.centerYAnchor),
            remotePlaceholderLabel.leadingAnchor.constraint(
                greaterThanOrEqualTo: safeArea.leadingAnchor,
                constant: TwilioCallOverlayView.horizontalMargin
            ),
            remotePlaceholderLabel.trailingAnchor.constraint(
                lessThanOrEqualTo: safeArea.trailingAnchor,
                constant: -TwilioCallOverlayView.horizontalMargin
            ),

            localVideoView.topAnchor.constraint(equalTo: safeArea.topAnchor, constant: 16),
            localVideoView.trailingAnchor.constraint(equalTo: safeArea.trailingAnchor, constant: -16),
            localVideoView.widthAnchor.constraint(equalToConstant: 120),
            localVideoView.heightAnchor.constraint(equalToConstant: 180),

            statusLabel.leadingAnchor.constraint(equalTo: controlsStack.leadingAnchor),
            statusLabel.trailingAnchor.constraint(equalTo: controlsStack.trailingAnchor),
            statusLabel.bottomAnchor.constraint(equalTo: controlsStack.topAnchor, constant: -12),

            controlsStack.centerXAnchor.constraint(equalTo: safeArea.centerXAnchor),
            controlsStack.leadingAnchor.constraint(
                greaterThanOrEqualTo: safeArea.leadingAnchor,
                constant: TwilioCallOverlayView.horizontalMargin
            ),
            controlsStack.trailingAnchor.constraint(
                lessThanOrEqualTo: safeArea.trailingAnchor,
                constant: -TwilioCallOverlayView.horizontalMargin
            ),
            controlsStack.widthAnchor.constraint(lessThanOrEqualToConstant: maxControlsWidth),
            fullWidthControls,
            controlsStack.bottomAnchor.constraint(equalTo: safeArea.bottomAnchor, constant: -20),
            controlsStack.heightAnchor.constraint(equalToConstant: 48)
        ])
    }

    private func configureControlButton(_ button: UIButton, background: UIColor = UIColor.white.withAlphaComponent(0.2)) {
        button.backgroundColor = background
        button.layer.cornerRadius = 10
        button.layer.masksToBounds = true
        button.setTitleColor(.white, for: .normal)
        button.titleLabel?.font = .systemFont(ofSize: 14, weight: .semibold)
    }

    @objc private func didTapMic() {
        onToggleMicrophone?()
    }

    @objc private func didTapCamera() {
        onToggleCamera?()
    }

    @objc private func didTapLeave() {
        onLeave?()
    }
}
