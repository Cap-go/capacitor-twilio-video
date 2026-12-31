// Rollup cannot map an external dynamic `import()` to a global in IIFE output, so resolve it by hand.
const nativeSurfaceGlobal = {
  name: 'native-surface-global',
  renderDynamicImport({ format, targetModuleId }) {
    if (format !== 'iife' || targetModuleId !== '@capgo/capacitor-native-surface') {
      return null;
    }
    return { left: '((_id) => Promise.resolve(globalThis.capacitorNativeSurface))(', right: ')' };
  },
};

export default {
  input: 'dist/esm/index.js',
  output: [
    {
      file: 'dist/plugin.js',
      format: 'iife',
      name: 'capacitorCapacitorTwilioVideo',
      globals: {
        '@capacitor/core': 'capacitorExports',
      },
      sourcemap: true,
      inlineDynamicImports: true,
    },
    {
      file: 'dist/plugin.cjs.js',
      format: 'cjs',
      sourcemap: true,
      inlineDynamicImports: true,
    },
  ],
  plugins: [nativeSurfaceGlobal],
  external: ['@capacitor/core', '@capgo/capacitor-native-surface'],
};
