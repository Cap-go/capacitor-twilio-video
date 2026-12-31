import { registerPlugin } from '@capacitor/core';

import type { CapacitorTwilioVideoPlugin } from './definitions';

export const CapacitorTwilioVideo = registerPlugin<CapacitorTwilioVideoPlugin>('CapacitorTwilioVideo', {
  web: () => import('./web').then((m) => new m.CapacitorTwilioVideoWeb()),
});
