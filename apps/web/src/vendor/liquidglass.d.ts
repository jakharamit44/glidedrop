export interface LiquidGlassConfig {
  floating?: boolean;
  blurAmount?: number;
  refraction?: number;
  chromAberration?: number;
  edgeHighlight?: number;
  specular?: number;
  fresnel?: number;
  distortion?: number;
  cornerRadius?: number;
  zRadius?: number;
  shadowOpacity?: number;
  tintStrength?: number;
  brightness?: number;
}

export interface LiquidGlassInstance {
  markChanged(target?: HTMLElement | null): void;
}

export interface LiquidGlassInitOptions {
  root: HTMLElement;
  glassElements: HTMLElement[];
}

export declare const DEFAULTS: Record<string, number | boolean>;

export declare const LiquidGlass: {
  init(options: LiquidGlassInitOptions): Promise<LiquidGlassInstance>;
};

export declare function invalidateFontEmbedCache(): void;
