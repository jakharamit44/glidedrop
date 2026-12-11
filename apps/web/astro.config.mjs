import { defineConfig } from 'astro/config';

const isVercel = process.env.VERCEL === '1';
const vercelHost =
  process.env.VERCEL_PROJECT_PRODUCTION_URL || process.env.VERCEL_URL;

export default defineConfig({
  site:
    isVercel && vercelHost
      ? `https://${vercelHost}`
      : 'https://jakharamit44.github.io',
  base: isVercel ? '/' : '/glidedrop',
  outDir: './dist',
  publicDir: './public',
  build: {
    assets: 'assets',
    format: 'file',
  },
});
