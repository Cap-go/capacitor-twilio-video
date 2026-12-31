import { afterEach, describe, expect, mock, spyOn, test } from 'bun:test';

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

// Native Surface 9.1+ runs its web preview loop on requestAnimationFrame; stub it so the loop never schedules.
if (typeof (globalThis as Record<string, unknown>).requestAnimationFrame === 'undefined') {
  (globalThis as Record<string, unknown>).requestAnimationFrame = () => 0;
  (globalThis as Record<string, unknown>).cancelAnimationFrame = () => undefined;
}

const getSurfaceViewState = mock(
  async (): Promise<Record<string, unknown>> => ({ attached: false, trackType: 'remote', width: 0, height: 0 }),
);
mock.module('./plugin', () => ({ CapacitorTwilioVideo: { getSurfaceViewState } }));

const { Capacitor } = await import('@capacitor/core');
const { NativeSurfaceClient, NativeViewController } = await import('@capgo/capacitor-native-surface');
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
    // Native Surface 9.1+ draws a Canvas2D preview on web, so canvas mocks need a no-op 2D context.
    getContext: () => new Proxy({}, { get: () => () => undefined }),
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

describe('TwilioVideoSurface on native platforms', () => {
  const spies: { mockRestore: () => void }[] = [];

  function deferred(): { promise: Promise<void>; resolve: () => void } {
    let resolve: () => void = () => undefined;
    const promise = new Promise<void>((done) => {
      resolve = done;
    });
    return { promise, resolve };
  }

  function mockNative() {
    const mount = spyOn(NativeViewController.prototype, 'mount').mockResolvedValue('same-layer');
    const unmount = spyOn(NativeViewController.prototype, 'unmount').mockResolvedValue(undefined);
    const setVisible = spyOn(NativeViewController.prototype, 'setVisible').mockResolvedValue(undefined);
    const start = spyOn(NativeSurfaceClient.prototype, 'start').mockResolvedValue(undefined);
    const stop = spyOn(NativeSurfaceClient.prototype, 'stop').mockResolvedValue(undefined);
    const sendCommand = spyOn(NativeSurfaceClient.prototype, 'sendCommand').mockResolvedValue({ result: {} });
    const isNative = spyOn(Capacitor, 'isNativePlatform').mockReturnValue(true);
    spies.push(mount, unmount, setVisible, start, stop, sendCommand, isNative);
    return { mount, unmount, setVisible, start, stop, sendCommand };
  }

  afterEach(() => {
    spies.splice(0).forEach((spy) => spy.mockRestore());
    getSurfaceViewState.mockClear();
  });

  test('importing the package does not need a DOM', () => {
    const script = `
      if (typeof HTMLElement !== 'undefined') throw new Error('unexpected DOM');
      const m = await import('./index.ts');
      if (!m.CapacitorTwilioVideo || !m.TwilioVideoSurface) throw new Error('missing exports');
    `;
    const result = Bun.spawnSync([process.execPath, '-e', script], { cwd: import.meta.dir });
    expect(result.stderr.toString()).toBe('');
    expect(result.exitCode).toBe(0);
  });

  test('releases a partially started canvas client and keeps the original error', async () => {
    const native = mockNative();
    native.start.mockRejectedValueOnce(new Error('renderer failed'));
    native.stop.mockRejectedValueOnce(new Error('cleanup failed'));
    const surface = new TwilioVideoSurface(makeMockElement('CANVAS'));

    await expect(surface.start()).rejects.toThrow('renderer failed');
    expect(native.stop).toHaveBeenCalledTimes(1);
    expect(surface.isRunning).toBe(false);

    await surface.start();
    expect(surface.isRunning).toBe(true);
  });

  test('releases a partially mounted native view', async () => {
    const native = mockNative();
    native.mount.mockRejectedValueOnce(new Error('mount failed'));
    const surface = new TwilioVideoSurface(makeMockElement('DIV'));

    await expect(surface.start()).rejects.toThrow('mount failed');
    expect(native.unmount).toHaveBeenCalledTimes(1);
    expect(surface.isRunning).toBe(false);
  });

  test('does not remount the native view when stopped during a track change', async () => {
    const native = mockNative();
    const surface = new TwilioVideoSurface(makeMockElement('DIV'));
    await surface.start();

    const pendingUnmount = deferred();
    native.unmount.mockReturnValueOnce(pendingUnmount.promise);
    const change = surface.setTrack({ trackType: 'local' });
    await Promise.resolve();
    const stopped = surface.stop();
    expect(surface.isRunning).toBe(false);
    pendingUnmount.resolve();

    expect((await change).attached).toBe(false);
    await stopped;
    expect(native.mount).toHaveBeenCalledTimes(1);
    expect(surface.isRunning).toBe(false);
  });

  test('keeps the surface hidden across a track change', async () => {
    const native = mockNative();
    const surface = new TwilioVideoSurface(makeMockElement('DIV'));
    await surface.start();
    await surface.setVisible(false);
    native.setVisible.mockClear();

    await surface.setTrack({ trackType: 'local' });
    expect(native.mount).toHaveBeenCalledTimes(2);
    expect(native.setVisible.mock.calls).toEqual([[false]]);
  });

  test('reports same-layer attachment from the native view', async () => {
    mockNative();
    const surface = new TwilioVideoSurface(makeMockElement('DIV'), { surfaceId: 'tile' });
    await surface.start();
    expect((await surface.getState()).attached).toBe(false);
    expect(getSurfaceViewState).toHaveBeenLastCalledWith({ surfaceId: 'tile' });

    getSurfaceViewState.mockResolvedValueOnce({ attached: true, trackType: 'local', width: 640, height: 360 });
    expect(await surface.setTrack({ trackType: 'local' })).toEqual({
      trackType: 'local',
      participantSid: undefined,
      attached: true,
      width: 640,
      height: 360,
    });
  });

  test('omitting the participant clears the previous selector', async () => {
    const native = mockNative();
    const surface = new TwilioVideoSurface(makeMockElement('CANVAS'), { participantSid: 'PA_OLD' });
    await surface.start();

    const state = await surface.setTrack({ trackType: 'remote' });
    expect(native.sendCommand).toHaveBeenLastCalledWith('setTrack', { trackType: 'remote', participantSid: '' });
    expect(state.participantSid).toBeUndefined();
  });

  test('trusts the track type and empty selector reported by the producer', async () => {
    const native = mockNative();
    const surface = new TwilioVideoSurface(makeMockElement('CANVAS'), { trackType: 'local', participantSid: 'PA_OLD' });
    await surface.start();

    native.sendCommand.mockResolvedValueOnce({ result: { trackType: 'remote', participantSid: '', attached: true } });
    const reported = await surface.getState();
    expect(reported.trackType).toBe('remote');
    expect(reported.participantSid).toBeUndefined();
    expect(reported.attached).toBe(true);

    const fallback = await surface.getState();
    expect(fallback.trackType).toBe('local');
    expect(fallback.participantSid).toBe('PA_OLD');
  });

  test('direct track commands update the cached target only when they succeed', async () => {
    const native = mockNative();
    const surface = new TwilioVideoSurface(makeMockElement('CANVAS'), { trackType: 'local' });
    await surface.start();

    native.sendCommand.mockRejectedValueOnce(new Error('command failed'));
    await expect(surface.sendCommand('switchTrack', { trackType: 'remote' })).rejects.toThrow('command failed');
    expect((await surface.getState()).trackType).toBe('local');

    native.sendCommand.mockResolvedValueOnce({ result: { trackType: 'remote', participantSid: '' } });
    await surface.sendCommand('switchTrack', { trackType: 'remote' });
    await surface.setTrack({ participantSid: 'PA_NEW' });
    expect(native.sendCommand).toHaveBeenLastCalledWith('setTrack', { trackType: 'remote', participantSid: 'PA_NEW' });
  });

  test('a rejected setTrack keeps the previous selector in canvas mode', async () => {
    const native = mockNative();
    const surface = new TwilioVideoSurface(makeMockElement('CANVAS'), { trackType: 'remote', participantSid: 'PA_A' });
    await surface.start();

    native.sendCommand.mockRejectedValueOnce(new Error('command failed'));
    await expect(surface.setTrack({ trackType: 'local' })).rejects.toThrow('command failed');
    const kept = await surface.getState();
    expect(kept.trackType).toBe('remote');
    expect(kept.participantSid).toBe('PA_A');

    await surface.setTrack({ participantSid: 'PA_B' });
    expect(native.sendCommand).toHaveBeenLastCalledWith('setTrack', { trackType: 'remote', participantSid: 'PA_B' });
    expect((await surface.getState()).participantSid).toBe('PA_B');
  });

  test('a rejected setTrack keeps the previous selector in same-layer mode', async () => {
    const native = mockNative();
    const surface = new TwilioVideoSurface(makeMockElement('DIV'), { trackType: 'remote', participantSid: 'PA_A' });
    await surface.start();

    native.mount.mockRejectedValueOnce(new Error('mount failed'));
    await expect(surface.setTrack({ trackType: 'local' })).rejects.toThrow('mount failed');
    expect(surface.isRunning).toBe(false);
    const kept = await surface.getState();
    expect(kept.trackType).toBe('remote');
    expect(kept.participantSid).toBe('PA_A');
  });

  test('a failed state query after a remount keeps the previous selector in same-layer mode', async () => {
    const native = mockNative();
    const surface = new TwilioVideoSurface(makeMockElement('DIV'), { trackType: 'remote', participantSid: 'PA_A' });
    await surface.start();

    getSurfaceViewState.mockRejectedValueOnce(new Error('query failed'));
    await expect(surface.setTrack({ trackType: 'local' })).rejects.toThrow('query failed');
    expect(native.mount).toHaveBeenCalledTimes(2);
    // The previous view and the remounted one are both released.
    expect(native.unmount).toHaveBeenCalledTimes(2);
    expect(surface.isRunning).toBe(false);
    expect(surface.resolvedPlacement).toBeNull();
    const kept = await surface.getState();
    expect(kept.trackType).toBe('remote');
    expect(kept.participantSid).toBe('PA_A');

    const switched = await surface.setTrack({ participantSid: 'PA_B' });
    expect(switched.trackType).toBe('remote');
    expect(switched.participantSid).toBe('PA_B');
  });

  test('a selector from the options bag is used first and stays cleared after a remount', async () => {
    const native = mockNative();
    const mounted: unknown[] = [];
    native.mount.mockImplementation(async function (this: unknown) {
      mounted.push((this as { options: { options: Record<string, string> } }).options.options.participantSid);
      return 'same-layer';
    });
    const surface = new TwilioVideoSurface(makeMockElement('DIV'), { options: { participantSid: 'PA_OLD' } });
    await surface.start();
    await surface.setTrack({ participantSid: '' });
    expect(mounted).toEqual(['PA_OLD', '']);
  });

  test('uses worker rendering by default only for canvases it owns', async () => {
    const native = mockNative();
    const canvas = makeMockElement('CANVAS');
    const div = makeMockElement('DIV');
    (div as unknown as { ownerDocument: unknown }).ownerDocument = { createElement: () => makeMockElement('CANVAS') };
    const useWorker: unknown[] = [];
    native.start.mockImplementation(async function (this: unknown) {
      useWorker.push((this as { options: { useWorker?: boolean } }).options.useWorker);
    });

    const surfaces = [
      new TwilioVideoSurface(canvas),
      new TwilioVideoSurface(div, { mode: 'canvas' }),
      new TwilioVideoSurface(canvas, { useWorker: true }),
    ];
    for (const surface of surfaces) {
      await surface.start();
    }
    expect(useWorker).toEqual([false, true, true]);
  });
});
