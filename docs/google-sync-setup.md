# Live Gmail + Google Calendar sync — setup

The code is live in the app (Automatic sync screen). It stays off —
returning `503 {"error":"Google sync not configured"}` — until the
Google OAuth client below is created and its env vars are set on Render.
One Google connect covers **both** Gmail and Calendar, read-only
(`gmail.readonly` + `calendar.readonly`), or only the source(s) ticked
in the app. Sync **auto-saves** dates and reminders that have a title and a valid
date (duplicates already on the board are skipped) into an "Added ✓"
list with Undo per item; anything missing a title or date stays as an
Add/Dismiss confirm card.

## 1. Google Cloud project

1. Go to https://console.cloud.google.com/ signed in as the project
   owner (for example, `owner@example.com`).
2. Top bar project picker → **New Project** → name it
   `family-deadline-board` → Create, then select that project.

## 2. Enable the APIs

1. **APIs & Services → Library**.
2. Search **Gmail API** → Enable.
3. Search **Google Calendar API** → Enable.

## 3. OAuth consent screen

1. **APIs & Services → OAuth consent screen**.
2. User type: **External** → Create.
3. App name: `SnapNudge`. User support email:
   `owner@example.com`. Developer contact email: `owner@example.com`.
   Replace both placeholders with the deployment owner’s real contact
   address in Google Cloud; do not commit that address to this public repo.
   Save and continue.
4. Scopes: **Add or remove scopes** → add
   `https://www.googleapis.com/auth/gmail.readonly` and
   `https://www.googleapis.com/auth/calendar.readonly`.
   Save and continue.
5. Test users: **Add users** → `owner@example.com` (replace with the
   owner’s Google account, and add Member Two’s email if they will connect). Save and continue.
6. Leave publishing status as **Testing** for now. In Testing mode only
   listed test users can connect, and Google refresh tokens expire after
   7 days — reconnecting from the app fixes it. Before beta families
   connect, submit the app for Google verification (read-only Gmail is a
   restricted scope, so verification is required for public use).

## 4. OAuth web client

1. **APIs & Services → Credentials → Create credentials → OAuth client ID**.
2. Application type: **Web application**. Name: `family-deadline-board-api`.
3. **Authorized redirect URIs → Add URI**, exactly:
   `https://family-deadline-board-api.onrender.com/api/google/callback`
4. Create. Copy the **Client ID** and **Client secret** (do not paste
   them in chat or commit them to git).

## 5. Render env vars

Render → Web Service **family-deadline-board-api** → **Environment** →
add:

| Name | Value |
|---|---|
| `GOOGLE_CLIENT_ID` | Client ID from step 4 |
| `GOOGLE_CLIENT_SECRET` | Client secret from step 4 |
| `GOOGLE_REDIRECT_URI` | `https://family-deadline-board-api.onrender.com/api/google/callback` (optional; this is the default) |
| `FRONTEND_URL` | `https://snapnudge.vercel.app` (optional; this is the default) |

Save Changes — Render redeploys automatically.

## 6. Test

1. Open https://snapnudge.vercel.app/ → log in with the
   family code → **☰ Menu → Connect Gmail/Calendar** (or Connect on
   the board).
2. Tap **Connect Gmail & Calendar** → approve the read-only consent as a
   test user. You return to your board home with "Google connected ✓" (the callback carries `familyId`, so this works even if you started on the old family-deadline-board domain and land on snapnudge.vercel.app).
3. Tap **Sync now**. Items come from the last 30 days of
   meaningful Gmail only (bills/payment due, school deadlines/forms,
   appointments, RSVP/sign-ups, deliveries needing action, real
   coupons only (earned dollar cash/rewards, kept with a check-by date when no expiry is stated, or a coupon/code 40%+ / $-off with expiry; store-credit promos skipped and auto-deleted),
   real applied-job interviews/action-required with company + date,
   max 50; sales/promos/newsletters/holiday notes, job
   alerts/opportunities, build/deployment/GitHub/Render mail and
   trade confirmations skipped (existing such clutter auto-deleted
   any date), strictly today/future dates, past synced items
   auto-delete daily) and all upcoming
   Calendar events in the next 365 days (paginated, safety cap 1000).
   Settings shows the last sync result (Gmail/Calendar added/skipped).
4. Items with a title + date auto-save with Undo (duplicates already on
   the board skipped). Anything missing a title or date waits as an
   **Add**/**Dismiss** confirm card.

## How it works / privacy

- Each family member connects their OWN Google account:
  `GET /api/google/connect?familyId=&member=` → Google consent
  (`access_type=offline`, `prompt=consent select_account` so the next
  member can pick their account, `state=familyId:sources:member`).
- `GET /api/google/callback` exchanges the code and stores the refresh
  token on that member's `GoogleConnection` row server-side; it is
  never returned in API JSON. The same Google account connected again
  reuses its row (relabelled) instead of double-syncing. The old
  single family-level token migrates to the first member on first
  read/sync.
- `POST /api/families/{id}/google/disconnect` with `{connectionId}`
  revokes + deletes only that member's connection; other members
  keep syncing. Removing a board member also disconnects them.
- `POST /api/families/{id}/google/sync` refreshes an access token,
  reads Gmail/Calendar, runs each NEW Gmail message (seen message ids
  are remembered per connection and skipped; max 10 new per
  connection per sync, and the
  hourly job yields Gemini quota to photo reads and stops on AI-busy)
  through Gemini extraction, parses Calendar events directly with no
  AI call, drops past-dated extractions, logs
  per-source found/kept/skipped counts, and returns
  `{proposals: [{...extraction, source: "gmail"|"calendar"}], counts}`
  unsaved.
- Mail and events are read only to find dates and reminders and are not stored.
- Connect is one-time per member: after consent the backend syncs
  every member connection hourly on its own (same item from two
  members' accounts dedupes to one board item) — new title+date items save to
  the board server-side (duplicates skipped, dateless extractions
  still wait for a manual Sync now confirm card) and a push
  notification goes to subscribed phones, so nobody has to open the
  app. Opening the app also auto-syncs silently (throttled to once
  per 30 minutes, toast only when something new was added) and the
  home Sync button hides. Manual Sync now stays on the Automatic
  sync screen and in Settings. (Free Render tier sleeps when idle;
  the keep-warm ping keeps the hourly job running, otherwise it
  catches up on the next wake.)
- To disconnect: Settings → Disconnect next to your name (revokes at
  Google best-effort and deletes only your connection), or remove
  access at https://myaccount.google.com/permissions.
