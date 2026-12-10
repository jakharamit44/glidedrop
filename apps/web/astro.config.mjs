import { defineConfig } from 'astro/config';

export default defineConfig({
  site: 'https://jakharamit44.github.io',
  base: '/glidedrop',
  outDir: './dist',
  publicDir: './public',
  build: {
    assets: 'assets',
    format: 'file',
  },
});
