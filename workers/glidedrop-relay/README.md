# GlideDrop Blind E2EE Relay (Cloudflare Workers Free Tier)

Stateless, end-to-end encrypted WebSocket relay powered by Cloudflare Workers and two SQLite-backed Durable Objects (`RELAY_ADMISSION` and `RELAY_ROOM`, compatible with the **Workers Free** plan). File keys live solely in the receiver share URL fragment (`#k=...`) and are never transmitted to the Worker.

## Admission & Rate Limits

* **Global capacity**: `512` active sockets across the relay (`HTTP 429` above limit).
* **Per-source capacity**: `32` concurrent sockets per SHA-256 hashed source address.
* **Per-room receiver capacity**: `8` concurrent receivers per room.
* **Message rate limit**: `6,000` messages per minute per socket via an O(1) two-window sliding counter stored on the WebSocket attachment (zero Durable Object storage transactions per frame).
* **Frame ceiling**: `2 MiB` max relay frame (`1 MiB` max sender binary chunk, `4 KiB` max receiver control text).
* **Lease lifecycle**: `30`-minute idle leases renewed automatically for active transfers, released immediately on disconnect, sender reconnect, or `1008`/`1009` server close.

## Deploy Free in 3 Commands

```bash
cd workers/glidedrop-relay
npm install
npx wrangler login
npx wrangler deploy
```

Wrangler outputs your live relay URL, e.g. `https://glidedrop-relay.<your-subdomain>.workers.dev`.
Paste that URL into **GlideDrop → Settings → Cloudflare Relay URL** (or directly inside the **Share via Browser** sheet).
