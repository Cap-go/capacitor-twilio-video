/** Build-time settings under `plugins.CapacitorTwilioVideo` in capacitor.config.ts. */
export interface CapacitorTwilioVideoConfig {
  /**
   * Compile in DOM participant tiles (`TwilioVideoSurface`, Mode A canvas and Mode B same-layer, built on Native Surface).
   * Disabled by default. Run `bunx cap sync` and rebuild the native app after changing it.
   * The sync hook adds the native code for Swift Package Manager and Android; CocoaPods apps also add the Podfile lines from the README.
   * @default false
   */
  nativeSurface?: boolean;
}

/**
 * Capacitor API for joining Twilio Video rooms with a native in-app call surface.
 */
export interface CapacitorTwilioVideoPlugin {
  /**
   * Store and validate a Twilio Video access token minted by your backend.
   */
  login(options: { accessToken: string }): Promise<{ success: boolean }>;

  /**
   * Clear the cached access token and leave the active room.
   */
  logout(): Promise<{ success: boolean }>;

  /**
   * Check whether a valid Twilio token is currently cached on the device.
   */
  isLoggedIn(): Promise<{ isLoggedIn: boolean; hasValidToken: boolean; identity?: string }>;

  /**
   * Join a Twilio room and optionally present the plugin's native in-app call overlay.
   *
   * `showOverlay` defaults to `true` on Android and iOS: omitting it still presents the native overlay.
   * Set `showOverlay: false` when rendering participant video tracks inside your own DOM
   * layout via `TwilioVideoSurface` (requires `plugins.CapacitorTwilioVideo.nativeSurface: true`).
   */
  joinRoom(options: {
    roomName: string;
    enableAudio?: boolean;
    enableVideo?: boolean;
    showOverlay?: boolean;
  }): Promise<{ success: boolean }>;

  /**
   * Get the track attachment state of a mounted `'same-layer'` `TwilioVideoSurface` native view.
   *
   * `TwilioVideoSurface.getState()` calls this for you. `attached` is `false` while the view is waiting
   * for its track, or when no view is mounted for `surfaceId`. `width` and `height` are `0` when unknown.
   */
  getSurfaceViewState(options: { surfaceId: string }): Promise<{
    attached: boolean;
    trackType?: 'local' | 'remote';
    participantSid?: string;
    width: number;
    height: number;
  }>;

  /**
   * Leave the current room if connected.
   */
  leaveRoom(): Promise<{ success: boolean }>;

  /**
   * Enable/disable local microphone publishing.
   */
  setMicrophoneEnabled(options: { enabled: boolean }): Promise<{ success: boolean; enabled: boolean }>;

  /**
   * Enable/disable local camera publishing.
   */
  setCameraEnabled(options: { enabled: boolean }): Promise<{ success: boolean; enabled: boolean }>;

  /**
   * Return the current room name, media state, and participant count.
   */
  getCallStatus(): Promise<{
    hasActiveCall: boolean;
    callState: 'idle' | 'connecting' | 'connected' | 'reconnecting' | 'disconnected';
    roomName?: string;
    participantCount: number;
    isMicrophoneEnabled: boolean;
    isCameraEnabled: boolean;
  }>;

  /**
   * Check microphone permission state.
   */
  checkMicrophonePermission(): Promise<{ granted: boolean }>;

  /**
   * Request microphone permission.
   */
  requestMicrophonePermission(): Promise<{ granted: boolean }>;

  /**
   * Check camera permission state.
   */
  checkCameraPermission(): Promise<{ granted: boolean }>;

  /**
   * Request camera permission.
   */
  requestCameraPermission(): Promise<{ granted: boolean }>;

  /**
   * Listen for room connected events.
   */
  addListener(
    eventName: 'roomConnected',
    listenerFunc: (data: { roomName: string; participantCount: number }) => void,
  ): Promise<PluginListenerHandle>;

  /**
   * Listen for room disconnected events.
   */
  addListener(
    eventName: 'roomDisconnected',
    listenerFunc: (data: { roomName?: string; error?: string }) => void,
  ): Promise<PluginListenerHandle>;

  /**
   * Listen for participant connected events.
   */
  addListener(
    eventName: 'participantConnected',
    listenerFunc: (data: { roomName: string; identity: string; participantCount: number }) => void,
  ): Promise<PluginListenerHandle>;

  /**
   * Listen for participant disconnected events.
   */
  addListener(
    eventName: 'participantDisconnected',
    listenerFunc: (data: { roomName: string; identity: string; participantCount: number }) => void,
  ): Promise<PluginListenerHandle>;

  /**
   * Listen for reconnection start events.
   */
  addListener(
    eventName: 'roomReconnecting',
    listenerFunc: (data: { roomName: string; error?: string }) => void,
  ): Promise<PluginListenerHandle>;

  /**
   * Listen for reconnection success events.
   */
  addListener(
    eventName: 'roomReconnected',
    listenerFunc: (data: { roomName: string }) => void,
  ): Promise<PluginListenerHandle>;

  /**
   * Remove every listener registered through this plugin instance.
   */
  removeAllListeners(): Promise<void>;

  /**
   * Get the native Capacitor plugin version.
   *
   * On web, resolves with `{ version: 'web' }`.
   *
   * On a native binary built before this method existed (9.1.0), the call rejects with
   * code `UNIMPLEMENTED`: treat that as a plugin version older than 9.1.0.
   *
   * @returns Promise that resolves with the plugin version
   * @since 9.1.0
   */
  getPluginVersion(): Promise<{ version: string }>;
}

export interface PluginListenerHandle {
  remove: () => Promise<void>;
}
