/* Lightweight CSS-glass compatibility shim (replaces html-to-image + WebGL multi-pass blur) */
export const DEFAULTS = {
  blurAmount: 0,
  refraction: 0.69,
  chromAberration: 0.05,
  edgeHighlight: 0.05,
  specular: 0,
  fresnel: 1,
  distortion: 0,
  cornerRadius: 65,
  zRadius: 40,
  opacity: 1,
  saturation: 0,
  tintStrength: 0,
  brightness: 0,
  shadowOpacity: 0.3,
  shadowSpread: 10,
  shadowOffsetY: 1,
  floating: false,
  button: false,
  bevelMode: 0,
};

export const LiquidGlass = {
  async init() {
    return {
      markChanged() {},
    };
  },
};

export function invalidateFontEmbedCache() {}
