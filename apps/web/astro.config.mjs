import { defineConfig } from 'astro/config';

const isGitHubPages = process.env.GITHUB_PAGES === 'true';
const vercelHost =
  process.env.VERCEL_PROJECT_PRODUCTION_URL || process.env.VERCEL_URL;

export default defineConfig({
  site: isGitHubPages
    ? 'https://jakharamit44.github.io'
    : vercelHost
      ? `https://${vercelHost}`
      : 'https://glidedrop.vercel.app',
  base: isGitHubPages ? '/glidedrop' : '/',
  outDir: './dist',
  publicDir: './public',
  build: {
    assets: 'assets',
    format: 'file',
  },
  vite: {
    build: {
      assetsInlineLimit: (filePath) => (filePath.endsWith('.js') ? false : undefined),
      cssTarget: ['chrome100', 'firefox100', 'safari16'],
    },
  },
});
