# Exify Backend & Invite Link

Cloud relay server (`:relay-server` + `:sync-protocol`) and static invite deep-link site (`web-invite/`) for the Exify Android synchronized listening app.

## Deploy Relay on Render (Free Docker Tier)

1. Open [Render Dashboard](https://dashboard.render.com/) -> **New +** -> **Blueprint** (or **Web Service**).
2. Connect this `ASIKKANI/exify-backend` repository.
3. Render automatically reads `render.yaml` (`./relay-server/Dockerfile`, free plan, health check `/health`).
4. Once live, copy your service URL (e.g. `https://exify-relay.onrender.com`).

## Deploy Invite Page on Vercel (Free Hobby Tier)

1. Open [Vercel New Project](https://vercel.com/new) and import `ASIKKANI/exify-backend`.
2. Set **Root Directory** to `web-invite` (leave Framework Preset as `Other` and Build Command empty).
3. Click **Deploy** and copy your Vercel URL (e.g. `https://exify-jam.vercel.app`).
4. Optional: edit `web-invite/config.js` (`defaultRelayUrl`) if you want shorter links without `?r=...`.

## Connect in the Exify Android App

1. Open **Exify -> Join a Session -> Global Relay**.
2. Paste your Render URL into **Relay Server URL** and your Vercel URL into **Vercel Invite Link Site**.
3. Go back to Lobby (or Open Music Library) and tap **Host Jam Room** — Exify mints a unique Vercel invite link you can tap **Share Link** to send to friends.
