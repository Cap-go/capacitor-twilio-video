import { describe, expect, test } from 'bun:test';

class MockHTMLElement {}

if (typeof (globalThis as Record<string, unknown>).HTMLElement === 'undefined') {
  (globalThis as Record<string, unknown>).HTMLElement = MockHTMLElement;
}

if (typeof (globalThis as Record<string, unknown>).window === 'undefined') {
  (globalThis as Record<string, unknown>).window = {
    devicePixelRatio: 1,
    innerHeight: 800,
    scrollX: 0,
    scrollY: 0,
    addEventListener: () => undefined,
    removeEventListener: () => undefined,
  };
}

const { TwilioVideoSurface } = await import('./surface');

function makeMockElement(tagName: string): HTMLElement {
  return {
    tagName,
    style: {} as CSSStyleDeclaration,
    getBoundingClientRect: () => ({
      left: 0,
      top: 0,
      width: 320,
      height: 180,
      right: 320,
      bottom: 180,
      x: 0,
      y: 0,
      toJSON: () => ({}),
    }),
    addEventListener: () => undefined,
    removeEventListener: () => undefined,
    getContext: () => null,
    appendChild: (child: HTMLElement) => child,
    remove: () => undefined,
  } as unknown as HTMLElement;
}

describe('TwilioVideoSurface', () => {
  test('defaults to canvas mode for canvas elements and same-layer for non-canvas elements', () => {
    const canvas = makeMockElement('CANVAS') as HTMLCanvasElement;
    const div = makeMockElement('DIV');

    const canvasSurface = new TwilioVideoSurface(canvas, { trackType: 'local' });
    const viewSurface = new TwilioVideoSurface(div, { trackType: 'remote', participantSid: 'PA123' });

    expect(canvasSurface.mode).toBe('canvas');
    expect(viewSurface.mode).toBe('same-layer');
    expect(TwilioVideoSurface.PRODUCER_TYPE).toBe('twilio-video');
    expect(TwilioVideoSurface.VIEW_TYPE).toBe('twilio-video-view');
  });

  test('starts, updates track target, and stops cleanly in same-layer mode on web', async () => {
    const div = makeMockElement('DIV');
    const surface = new TwilioVideoSurface(div, {
      surfaceId: 'tile-1',
      mode: 'same-layer',
      trackType: 'remote',
      participantSid: 'PA_REMOTE_1',
    });

    await surface.start();
    expect(surface.isRunning).toBe(true);
    expect(surface.resolvedPlacement).toBe('same-layer');

    const initialState = await surface.getState();
    expect(initialState.trackType).toBe('remote');
    expect(initialState.participantSid).toBe('PA_REMOTE_1');

    const updated = await surface.setTrack({ trackType: 'local', participantSid: '' });
    expect(updated.trackType).toBe('local');
    expect(updated.participantSid).toBeUndefined();

    await surface.stop();
    expect(surface.isRunning).toBe(false);
    expect(surface.resolvedPlacement).toBeNull();
  });

  test('starts, switches track, and stops cleanly in canvas mode on web', async () => {
    const canvas = makeMockElement('CANVAS') as HTMLCanvasElement;
    const surface = new TwilioVideoSurface(canvas, {
      surfaceId: 'canvas-tile-1',
      mode: 'canvas',
      trackType: 'local',
      width: 640,
      height: 360,
    });

    await surface.start();
    expect(surface.isRunning).toBe(true);

    const switched = await surface.setTrack({ trackType: 'remote', participantSid: 'PA_42' });
    expect(switched.trackType).toBe('remote');
    expect(switched.participantSid).toBe('PA_42');

    await surface.setVisible(false);
    expect(canvas.style.visibility).toBe('hidden');
    await surface.setVisible(true);
    expect(canvas.style.visibility).toBe('');

    await surface.stop();
    expect(surface.isRunning).toBe(false);
  });
});
