# Push notifications setup (VAPID)

Phone/browser pop-up reminders, day before + 30 minutes before
(morning of when no time is set), alongside the
email reminders. Each family member enables them on their own phone:
**⚙️ Settings → 🔔 Enable phone notifications**.

> **iPhone:** Apple only allows web push for home-screen apps. Tap
> Share → **Add to Home Screen** first, open the app from the
> home-screen icon, then enable notifications inside the app.
> Android/desktop Chrome work straight from the browser.

## Server setup: none needed

No manual Render env vars required. On first use the backend
generates an EC `prime256v1` VAPID keypair itself, persists it in
the `vapid_keys` table (singleton row, id 1), and reuses it across
restarts — important, because every subscription is tied to the
public key it was created with, so the key must never change.
`GET /api/push/public-key` serves the stored public key.

Optional env overrides on Render (`family-deadline-board-api` →
Environment), if you ever want to supply your own keypair:

| Variable | Value |
|---|---|
| `VAPID_PUBLIC_KEY` | base64url public key (safe to share) |
| `VAPID_PRIVATE_KEY` | base64url private key (**secret — never commit or paste in chat**) |
| `VAPID_SUBJECT` | `mailto:owner@example.com` (replace with the deployment owner’s
contact address, or use an https URL) |

If both key env vars are set they override the stored keypair
(setting only one is ignored). Warning: switching keys after people
have subscribed breaks their existing subscriptions — they would
need to re-enable notifications. Leave the env vars unset unless
you have a reason.

## How it works

- `frontend/public/sw.js` — service worker; shows the notification on
  `push`, opens/focuses the board on tap.
- Enable flow: `Notification.requestPermission()` →
  `PushManager.subscribe({userVisibleOnly, applicationServerKey})`
  with the key from `GET /api/push/public-key` → subscription posted
  to `POST /api/push/subscribe` (upsert by endpoint, keyed by family).
- `POST /api/push/unsubscribe` removes a device by endpoint.
- `ReminderService` sends push to every subscribed device on the
  family board at the same day-before / 30-minutes-before moments as
  email (checked every minute so the last one lands on time);
  an item counts as reminded when at least one channel accepts.
- Dead subscriptions (push service returns 404/410) are deleted
  automatically.
- Backend library: `nl.martijndwars:web-push` (payload encryption +
  VAPID signing) with BouncyCastle.
