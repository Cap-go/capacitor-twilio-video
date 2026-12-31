import { Capacitor } from '@capacitor/core';
// Type-only on purpose: the package defines a custom element at module scope, so it must never be
// evaluated during SSR or in Node. The runtime module is loaded lazily by `start()`.
import type {
  NativeSurfaceClient,
  NativeViewController,
  NativeViewPlacement,
  SendSurfaceCommandResult,
  SurfaceTelemetry,
} from '@capgo/capacitor-native-surface';

import { CapacitorTwilioVideo } from './plugin';

/**
 * Rendering mode for {@link TwilioVideoSurface}.
 *
 * - `'canvas'` (Mode A): Streams live Twilio Video frames directly into a DOM `<canvas>`
 *   via `@capgo/capacitor-native-surface` (`producer: 'twilio-video'`), supporting full CSS
 *   grids, `border-radius`, transforms, clipping, scrolling containers, PiP cards, and HTML overlays
 *   with zero transparent-WebView hacks.
 * - `'same-layer'` (Mode B): Mounts a genuine native Twilio `VideoView` (iOS) / `VideoTextureView`
 *   (Android) via `NativeViewController` (`viewType: 'twilio-video-view'`).
 */
export type TwilioVideoSurfaceMode = 'canvas' | 'same-layer';

/**
 * Track source rendered by {@link TwilioVideoSurface}.
 */
export type TwilioVideoTrackType = 'local' | 'remote';

/**
 * Scaling mode for video frames inside the surface.
 */
export type TwilioVideoSurfaceResizeMode = 'cover' | 'contain' | 'fill';

/**
 * Options for switching the track rendered by an active {@link TwilioVideoSurface}.
 */
export interface TwilioVideoSurfaceTrackTarget {
  /**
   * Whether to render the local camera track or a remote participant track.
   * Omit to keep the current track type.
   */
  trackType?: TwilioVideoTrackType;
  /**
   * Remote participant SID (or identity) to render when `trackType` is `'remote'`.
   * Omit or pass an empty string to automatically attach to the first subscribed remote video track.
   */
  participantSid?: string;
}

/**
 * Current track attachment state reported by {@link TwilioVideoSurface.getState}.
 */
export interface TwilioVideoSurfaceState {
  trackType: TwilioVideoTrackType;
  participantSid?: string;
  /**
   * Whether a live Twilio video track is currently attached to the surface. A running surface that is
   * still waiting for its track reports `false`. Always `false` on web.
   */
  attached: boolean;
  /**
   * Width of the attached video in pixels, `0` when unknown.
   */
  width: number;
  /**
   * Height of the attached video in pixels, `0` when unknown.
   */
  height: number;
}

/**
 * Configuration options for {@link TwilioVideoSurface}.
 */
export interface TwilioVideoSurfaceOptions {
  /**
   * Surface rendering mode (`'canvas'` for Mode A GPU-to-Canvas, `'same-layer'` for Mode B native `VideoView`).
   * Defaults to `'canvas'` when passed an `HTMLCanvasElement`, otherwise `'same-layer'`.
   */
  mode?: TwilioVideoSurfaceMode;
  /**
   * Optional custom surface identifier.
   */
  surfaceId?: string;
  /**
   * Track type to render (`'local'` camera or `'remote'` participant).
   *
   * @default 'remote'
   */
  trackType?: TwilioVideoTrackType;
  /**
   * Optional remote participant SID (or identity) when `trackType` is `'remote'`.
   * When omitted, attaches to the first subscribed remote participant video track.
   */
  participantSid?: string;
  /**
   * Mirror the video horizontally. Defaults to `true` for `'local'` and `false` for `'remote'`.
   */
  mirror?: boolean;
  /**
   * Scaling behavior (`'cover'`, `'contain'`, or `'fill'`).
   *
   * @default 'cover'
   */
  resizeMode?: TwilioVideoSurfaceResizeMode;
  /**
   * Requested Mode A output width in physical pixels.
   */
  width?: number;
  /**
   * Requested Mode A output height in physical pixels.
   */
  height?: number;
  /**
   * Target frames per second for Mode A `'canvas'` streaming.
   *
   * @default 30
   */
  fps?: number;
  /**
   * Hardware H.264 target bitrate in bits/sec for Mode A `'canvas'` streaming.
   *
   * @default 4000000
   */
  bitrate?: number;
  /**
   * Decode in an OffscreenCanvas Web Worker in Mode A `'canvas'` streaming.
   *
   * Worker decoding permanently transfers control of the canvas, so a canvas you own can only be started
   * once with `useWorker: true`. It therefore defaults to `false` when you pass your own
   * `HTMLCanvasElement`, which keeps `stop()` then `start()` working, and to `true` when the surface
   * creates (and recreates) the canvas inside the element you pass.
   */
  useWorker?: boolean;
  /**
   * Forward canvas pointer events to the native producer in Mode A.
   *
   * @default false
   */
  forwardInput?: boolean;
  /**
   * Automatically send resize packets on canvas CSS resize in Mode A.
   *
   * @default false
   */
  autoResize?: boolean;
  /**
   * Placement strategy for Mode B `'same-layer'` hosting.
   *
   * @default 'same-layer'
   */
  placement?: NativeViewPlacement;
  /**
   * Optional enclosing overflow scroll container for Mode B `'same-layer'` embedding.
   */
  scrollContainer?: HTMLElement | null;
  /**
   * Additional string options forwarded to the native producer or view provider.
   */
  options?: Record<string, string>;
  /**
   * Called ~2x/sec with live Mode A encode/decode telemetry.
   */
  onTelemetry?: (stats: SurfaceTelemetry) => void;
  /**
   * Called on unrecoverable transport or decoder error.
   */
  onError?: (error: Error) => void;
}

function isCanvasElement(el: HTMLElement): el is HTMLCanvasElement {
  return (
    (typeof HTMLCanvasElement !== 'undefined' && el instanceof HTMLCanvasElement) ||
    el.tagName?.toUpperCase() === 'CANVAS'
  );
}

/**
 * Renders a live Twilio Video local or remote participant track inside any DOM element
 * using `@capgo/capacitor-native-surface` (Mode A GPU-to-Canvas `'twilio-video'` or
 * Mode B same-layer native `'twilio-video-view'`).
 */
export class TwilioVideoSurface {
  public static readonly PRODUCER_TYPE = 'twilio-video';
  public static readonly VIEW_TYPE = 'twilio-video-view';

  public readonly surfaceId: string;
  public readonly mode: TwilioVideoSurfaceMode;

  private readonly targetElement: HTMLElement;
  private readonly options: TwilioVideoSurfaceOptions;

  private managedCanvas: HTMLCanvasElement | null = null;
  private client: NativeSurfaceClient | null = null;
  private viewController: NativeViewController | null = null;
  private trackType: TwilioVideoTrackType;
  private participantSid?: string;
  private _resolvedPlacement: NativeViewPlacement | null = null;
  private _running = false;
  private _visible = true;
  private pendingStops = 0;
  private lifecycle: Promise<unknown> = Promise.resolve();

  constructor(element: HTMLCanvasElement | HTMLElement, options: TwilioVideoSurfaceOptions = {}) {
    this.targetElement = element;
    this.options = options;
    this.mode = options.mode ?? (isCanvasElement(element) ? 'canvas' : 'same-layer');
    this.trackType = options.trackType === 'local' ? 'local' : 'remote';
    this.participantSid = options.participantSid?.trim() || options.options?.participantSid?.trim() || undefined;
    this.surfaceId = options.surfaceId ?? `twilio_${Math.random().toString(36).slice(2, 10)}`;
  }

  public get isRunning(): boolean {
    return this._running && this.pendingStops === 0;
  }

  public get resolvedPlacement(): NativeViewPlacement | null {
    return this._resolvedPlacement;
  }

  /**
   * Start streaming (Mode A `'canvas'`) or mount the native Twilio `VideoView` (Mode B `'same-layer'`).
   */
  public start(): Promise<void> {
    return this.enqueue(async () => {
      if (this._running) {
        return;
      }
      this._running = true;

      try {
        if (this.mode === 'canvas') {
          await this.startCanvasMode();
        } else {
          await this.startSameLayerMode();
        }
      } catch (error) {
        await this.abortAfterFailure();
        throw error;
      }
    });
  }

  /**
   * Stop streaming or unmount the native Twilio `VideoView` and release resources.
   */
  public stop(): Promise<void> {
    this.pendingStops += 1;
    return this.enqueue(async () => {
      this.pendingStops -= 1;
      if (!this._running) {
        return;
      }
      this._running = false;
      await this.releaseResources();
    });
  }

  /**
   * Switch which local or remote participant track this surface renders.
   *
   * Omitting `participantSid` clears the current participant selector. When the change fails, the previous
   * track type and participant selector are kept.
   */
  public setTrack(target: TwilioVideoSurfaceTrackTarget): Promise<TwilioVideoSurfaceState> {
    return this.enqueue(async () => {
      const previousTrackType = this.trackType;
      const previousParticipantSid = this.participantSid;
      let trackType = previousTrackType;
      if (target.trackType !== undefined) {
        trackType = target.trackType === 'local' ? 'local' : 'remote';
      }
      const participantSid = target.participantSid?.trim() || undefined;

      if (this.isRunning && this.mode === 'canvas' && this.client && Capacitor.isNativePlatform()) {
        const response = await this.client.sendCommand('setTrack', {
          trackType,
          participantSid: participantSid ?? '',
        });
        // Only reached when the native producer accepted the change.
        this.trackType = trackType;
        this.participantSid = participantSid;
        return this.parseState(response.result);
      }

      this.trackType = trackType;
      this.participantSid = participantSid;
      if (!this.isRunning || this.mode === 'canvas') {
        return this.detachedState();
      }

      const previousController = this.viewController;
      this.viewController = null;
      this._resolvedPlacement = null;
      try {
        await previousController?.unmount();
        if (this.pendingStops > 0) {
          // stop() was requested while unmounting: do not bring the native view back.
          return this.detachedState();
        }
        await this.startSameLayerMode();
        // Awaited here so a failed state query also rolls back.
        return await this.getState();
      } catch (error) {
        this.trackType = previousTrackType;
        this.participantSid = previousParticipantSid;
        await this.abortAfterFailure();
        throw error;
      }
    });
  }

  /**
   * Query the current track attachment state from the native producer (Mode A) or native view (Mode B).
   */
  public async getState(): Promise<TwilioVideoSurfaceState> {
    if (!this.isRunning || !Capacitor.isNativePlatform()) {
      return this.detachedState();
    }
    if (this.mode === 'canvas') {
      if (!this.client) {
        return this.detachedState();
      }
      const response = await this.client.sendCommand('getState');
      return this.parseState(response.result);
    }
    const state = await CapacitorTwilioVideo.getSurfaceViewState({ surfaceId: this.surfaceId });
    return this.parseState({ ...state });
  }

  /**
   * Toggle visibility without tearing down the surface or native view.
   * The requested visibility is kept across `setTrack()` and restarts.
   */
  public async setVisible(visible: boolean): Promise<void> {
    this._visible = visible;
    if (this.mode === 'canvas') {
      this.applyCanvasVisibility();
      return;
    }
    await this.viewController?.setVisible(visible);
  }

  /**
   * Synchronize Mode B native view geometry immediately after manual DOM layout changes.
   */
  public async syncGeometry(): Promise<void> {
    if (this.viewController) {
      await this.viewController.syncGeometry();
    }
  }

  /**
   * Request an immediate H.264 IDR keyframe in Mode A (`'canvas'`).
   */
  public requestKeyFrame(): void {
    this.client?.requestKeyFrame();
  }

  /**
   * Send a custom command directly to the active Mode A `twilio-video` producer.
   *
   * `setTrack` and `switchTrack` run in order with the other track changes and update the current target.
   */
  public async sendCommand(command: string, payload?: Record<string, string>): Promise<SendSurfaceCommandResult> {
    if (command !== 'setTrack' && command !== 'switchTrack') {
      return this.client ? this.client.sendCommand(command, payload) : { result: {} };
    }
    return this.enqueue(async () => {
      if (!this.client) {
        return { result: {} };
      }
      const response = await this.client.sendCommand(command, payload);
      const { trackType, participantSid } = this.parseState(response.result);
      this.trackType = trackType;
      this.participantSid = participantSid;
      return response;
    });
  }

  private async startCanvasMode(): Promise<void> {
    const { NativeSurfaceClient } = await import('@capgo/capacitor-native-surface');
    const canvas = this.resolveCanvasElement();
    if (!this._visible) {
      this.applyCanvasVisibility();
    }
    const client = new NativeSurfaceClient(canvas, {
      surfaceId: this.surfaceId,
      producer: TwilioVideoSurface.PRODUCER_TYPE,
      width: this.options.width,
      height: this.options.height,
      fps: this.options.fps ?? 30,
      bitrate: this.options.bitrate ?? 4_000_000,
      useWorker: this.options.useWorker ?? this.managedCanvas !== null,
      forwardInput: this.options.forwardInput ?? false,
      autoResize: this.options.autoResize ?? false,
      options: this.buildNativeOptions(),
      onTelemetry: this.options.onTelemetry,
      onError: this.options.onError,
    });
    this.client = client;
    await client.start();
  }

  private async startSameLayerMode(): Promise<void> {
    const { NativeViewController } = await import('@capgo/capacitor-native-surface');
    const controller = new NativeViewController(this.targetElement, {
      surfaceId: this.surfaceId,
      viewType: TwilioVideoSurface.VIEW_TYPE,
      placement: this.options.placement ?? 'same-layer',
      scrollContainer: this.options.scrollContainer,
      options: this.buildNativeOptions(),
    });
    this.viewController = controller;
    this._resolvedPlacement = await controller.mount();
    if (!this._visible) {
      await controller.setVisible(false);
    }
  }

  /**
   * Run lifecycle operations one at a time, so a pending track change can never outlive a `stop()`.
   */
  private enqueue<T>(operation: () => Promise<T>): Promise<T> {
    const result = this.lifecycle.then(operation);
    this.lifecycle = result.catch(() => undefined);
    return result;
  }

  private async releaseResources(): Promise<void> {
    const activeClient = this.client;
    const activeController = this.viewController;
    this.client = null;
    this.viewController = null;
    this._resolvedPlacement = null;
    try {
      await activeClient?.stop();
      await activeController?.unmount();
    } finally {
      this.cleanupManagedCanvas();
    }
  }

  /**
   * Release everything that was partially started. Cleanup errors are dropped so callers can rethrow
   * the original failure.
   */
  private async abortAfterFailure(): Promise<void> {
    this._running = false;
    await this.releaseResources().catch(() => undefined);
  }

  private applyCanvasVisibility(): void {
    // Without a canvas yet (managed canvas before start), the stored visibility is applied by start().
    const target = this.managedCanvas ?? (isCanvasElement(this.targetElement) ? this.targetElement : null);
    if (target?.style) {
      target.style.visibility = this._visible ? '' : 'hidden';
    }
  }

  private buildNativeOptions(): Record<string, string> {
    const nativeOptions: Record<string, string> = {
      ...this.options.options,
      trackType: this.trackType,
      // Always set, so a cleared selector cannot come back from the options bag.
      participantSid: this.participantSid ?? '',
    };
    if (this.options.resizeMode) {
      nativeOptions.resizeMode = this.options.resizeMode;
    }
    if (this.options.mirror !== undefined) {
      nativeOptions.mirror = this.options.mirror ? 'true' : 'false';
    }
    return nativeOptions;
  }

  private resolveCanvasElement(): HTMLCanvasElement {
    if (isCanvasElement(this.targetElement)) {
      return this.targetElement;
    }
    if (this.managedCanvas) {
      return this.managedCanvas;
    }
    const doc = this.targetElement.ownerDocument ?? document;
    const canvas = doc.createElement('canvas');
    canvas.style.width = '100%';
    canvas.style.height = '100%';
    canvas.style.display = 'block';
    this.targetElement.appendChild(canvas);
    this.managedCanvas = canvas;
    return canvas;
  }

  private cleanupManagedCanvas(): void {
    if (this.managedCanvas) {
      this.managedCanvas.remove();
      this.managedCanvas = null;
    }
  }

  private detachedState(): TwilioVideoSurfaceState {
    return {
      trackType: this.trackType,
      participantSid: this.participantSid,
      attached: false,
      width: 0,
      height: 0,
    };
  }

  private parseState(result: Record<string, unknown> = {}): TwilioVideoSurfaceState {
    const { trackType, participantSid, attached, width, height } = result;
    return {
      trackType: trackType === 'local' || trackType === 'remote' ? trackType : this.trackType,
      // An empty selector is a valid native answer: it means "first subscribed remote track".
      participantSid: typeof participantSid === 'string' ? participantSid.trim() || undefined : this.participantSid,
      attached: Boolean(attached),
      width: typeof width === 'number' ? width : 0,
      height: typeof height === 'number' ? height : 0,
    };
  }
}
