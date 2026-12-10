# GlideDrop Blind E2EE Relay (Cloudflare Workers Free Tier)

Stateless, end-to-end encrypted WebSocket relay powered by Cloudflare Workers and SQLite-backed Durable Objects (compatible with the **Workers Free** plan). File keys live solely in the receiver share URL fragment (`#k=...`) and are never transmitted to the Worker.

## Deploy Free in 3 Commands

```bash
cd workers/glidedrop-relay
npm install
npx wrangler login
npx wrangler deploy
```

Wrangler outputs your live relay URL, e.g. `https://glidedrop-relay.<your-subdomain>.workers.dev`.
Paste that URL into **GlideDrop → Settings → Cloudflare Relay URL** (or directly inside the **Share via Browser** sheet).
