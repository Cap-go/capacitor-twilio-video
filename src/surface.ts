import { Capacitor } from '@capacitor/core';
import {
  NativeSurfaceClient,
  NativeViewController,
  type NativeViewPlacement,
  type SendSurfaceCommandResult,
  type SurfaceTelemetry,
} from '@capgo/capacitor-native-surface';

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
  attached: boolean;
  width: number;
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
   * Prefer OffscreenCanvas Web Worker decoding in Mode A `'canvas'` streaming.
   *
   * @default true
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

  constructor(element: HTMLCanvasElement | HTMLElement, options: TwilioVideoSurfaceOptions = {}) {
    this.targetElement = element;
    this.options = options;
    this.mode = options.mode ?? (isCanvasElement(element) ? 'canvas' : 'same-layer');
    this.trackType = options.trackType === 'local' ? 'local' : 'remote';
    this.participantSid = options.participantSid?.trim() || undefined;
    this.surfaceId = options.surfaceId ?? `twilio_${Math.random().toString(36).slice(2, 10)}`;
  }

  public get isRunning(): boolean {
    return this._running;
  }

  public get resolvedPlacement(): NativeViewPlacement | null {
    return this._resolvedPlacement;
  }

  /**
   * Start streaming (Mode A `'canvas'`) or mount the native Twilio `VideoView` (Mode B `'same-layer'`).
   */
  public async start(): Promise<void> {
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
      this._running = false;
      this.cleanupManagedCanvas();
      throw error;
    }
  }

  /**
   * Stop streaming or unmount the native Twilio `VideoView` and release resources.
   */
  public async stop(): Promise<void> {
    if (!this._running) {
      return;
    }
    this._running = false;
    this._resolvedPlacement = null;

    const activeClient = this.client;
    this.client = null;
    if (activeClient) {
      await activeClient.stop();
    }

    const activeController = this.viewController;
    this.viewController = null;
    if (activeController) {
      await activeController.unmount();
    }

    this.cleanupManagedCanvas();
  }

  /**
   * Switch which local or remote participant track this surface renders.
   */
  public async setTrack(target: TwilioVideoSurfaceTrackTarget): Promise<TwilioVideoSurfaceState> {
    if (target.trackType !== undefined) {
      this.trackType = target.trackType === 'local' ? 'local' : 'remote';
    }
    if ('participantSid' in target) {
      this.participantSid = target.participantSid?.trim() || undefined;
    }

    if (!this._running) {
      return this.localStateSnapshot(false);
    }

    if (this.mode === 'canvas' && this.client) {
      if (!Capacitor.isNativePlatform()) {
        return this.localStateSnapshot(false);
      }
      const payload: Record<string, string> = {
        trackType: this.trackType,
        participantSid: this.participantSid ?? '',
      };
      const response = await this.client.sendCommand('setTrack', payload);
      return this.parseStateResponse(response);
    }

    if (this.mode === 'same-layer' && this.viewController) {
      await this.viewController.unmount();
      this.viewController = null;
      await this.startSameLayerMode();
    }

    return this.localStateSnapshot(true);
  }

  /**
   * Query the current track attachment state from the native producer (Mode A) or local state (Mode B).
   */
  public async getState(): Promise<TwilioVideoSurfaceState> {
    if (this.mode === 'canvas' && this.client && this._running && Capacitor.isNativePlatform()) {
      const response = await this.client.sendCommand('getState');
      return this.parseStateResponse(response);
    }
    return this.localStateSnapshot(this._running);
  }

  /**
   * Toggle visibility without tearing down the surface or native view.
   */
  public async setVisible(visible: boolean): Promise<void> {
    if (this.viewController) {
      await this.viewController.setVisible(visible);
      return;
    }
    const target = this.managedCanvas ?? this.targetElement;
    if (target.style) {
      target.style.visibility = visible ? '' : 'hidden';
    }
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
   */
  public async sendCommand(command: string, payload?: Record<string, string>): Promise<SendSurfaceCommandResult> {
    if (!this.client) {
      return { result: {} };
    }
    return this.client.sendCommand(command, payload);
  }

  private async startCanvasMode(): Promise<void> {
    const canvas = this.resolveCanvasElement();
    const client = new NativeSurfaceClient(canvas, {
      surfaceId: this.surfaceId,
      producer: TwilioVideoSurface.PRODUCER_TYPE,
      width: this.options.width,
      height: this.options.height,
      fps: this.options.fps ?? 30,
      bitrate: this.options.bitrate ?? 4_000_000,
      useWorker: this.options.useWorker,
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
    const controller = new NativeViewController(this.targetElement, {
      surfaceId: this.surfaceId,
      viewType: TwilioVideoSurface.VIEW_TYPE,
      placement: this.options.placement ?? 'same-layer',
      scrollContainer: this.options.scrollContainer,
      options: this.buildNativeOptions(),
    });
    this.viewController = controller;
    this._resolvedPlacement = await controller.mount();
  }

  private buildNativeOptions(): Record<string, string> {
    const nativeOptions: Record<string, string> = {
      ...this.options.options,
      trackType: this.trackType,
    };
    if (this.participantSid) {
      nativeOptions.participantSid = this.participantSid;
    }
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

  private localStateSnapshot(attached: boolean): TwilioVideoSurfaceState {
    return {
      trackType: this.trackType,
      participantSid: this.participantSid,
      attached,
      width: 0,
      height: 0,
    };
  }

  private parseStateResponse(response: SendSurfaceCommandResult): TwilioVideoSurfaceState {
    const result = response.result ?? {};
    const trackType = result.trackType === 'local' ? 'local' : this.trackType;
    const rawSid = typeof result.participantSid === 'string' ? result.participantSid.trim() : '';
    return {
      trackType,
      participantSid: rawSid || this.participantSid,
      attached: Boolean(result.attached),
      width: typeof result.width === 'number' ? result.width : 0,
      height: typeof result.height === 'number' ? result.height : 0,
    };
  }
}
