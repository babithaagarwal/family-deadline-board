# SnapNudge

**Snap a notice, get a gentle nudge.**

A family-shared board for dates and reminders. Screenshot or photo a school notice, bill,
appointment, invite, or coupon — confident reads land on one
shared board sorted by person — with owners and reminders both parents can see.

**Live app:** https://snapnudge.vercel.app/
**API:** https://family-deadline-board-api.onrender.com

## Why

Families miss dates that arrive as screenshots, school notices, emails,
and coupons. General AI assistants are personal; this board is shared by the
whole family by default, school-first, and simple enough to open for
10 seconds: Today / This week, sorted by person, no chat.

## How it works

1. One person creates a family board and gets a family code.
2. Family members open the link and log in with that code — same board,
   assignments sync across phones.
3. Add an item by screenshot/photo, pasted text, or manual entry.
4. AI reads with a title and date (confidence ≥ 0.5 — invites
   especially) auto-save straight to the board with an Undo toast.
   Anything less certain goes to a confirm screen with source text and
   editable fields, and saves only when you tap Save. Event names are
   kept exactly as printed (never shortened to "Event"/"Festival"), and
   a deterministic backstop recovers the exact title, hosts, and named
   person from the source lines if the model drops them.
5. Invites/events naming no family member belong to **Everyone** (never
   guessed onto a child) and use the `event` category. Hosts
   ("Invited by …") are stored and shown separately from the person;
   an event named for a member (for example, "Member Two's Birthday Party")
   belongs to and is assigned to that member.
6. Assign an owner. Reminders default to day-before + 30 minutes before (morning-of when no time is set).
7. Tap an event's 📍 location (board card, item detail, or sync
   cards) to open it in Google Maps — a plain venue/address becomes
   a Maps search, a pasted Maps link is used as-is.

> Keep your family code safe: it is the login used to establish a device
> session. After that, Spring Security requires the private access token
> issued to that device; knowing a family id alone does not open a board.
> Add a recovery email when creating the board and a forgotten code can be
> emailed back (requires `RESEND_API_KEY` on the backend; see Roadmap).

## Features (v1)

- Board: Today / This week / Later, per-person filter chips, needs-owner badges
- Back navigation: Android system back / iPhone swipe-back returns to
  the previous in-app screen (history entry per screen); only at the
  Board does back leave the app
- Add: photo/screenshot upload (one or many at once; each photo is
  extracted in turn, title+date reads auto-save, unsure ones queue
  to confirm one by one) with AI extraction (Gemini) + preview,
  paste-text AI extraction, manual add; heuristic/manual fallback if AI is down
- Auto-save for extractions with title+date (≥0.5 confidence, or a
  clear event with time/place/hosts at ≥0.35) with Undo;
  confirm-before-save with source text for everything else
- To buy preview above the member names, collapsed by default; only
  its expand arrow opens/collapses it (Shopping › opens the list)
- Edit everywhere (✏️): board items (card + detail), shopping items
  (To buy preview, list rows incl. bought + check reminders),
  routines, sync Added items, Needs-a-check proposals before Add,
  board name, members/photos, recovery email. Item edit covers
  title/person/category/date/time/place/amount/action/hosts/assignees;
  moving date/time re-arms reminders. Item detail also assigns to
  one or more members, marks done, deletes
- Menu (☰, family only, collapsible sections): How it works, family
  board photo, Board members & photos (creator first in chips/Menu;
  Add member, rename/remove, tap a photo/initial to add or change
  their photo), family code share with copy button. No Shopping or
  Sync rows here — those live in the bottom nav / Settings.
- Settings (⚙️, collapsible sections): phone notifications,
  Gmail/Calendar sync choices + Disconnect Google, recovery email,
  Comments or suggestions, log out / switch family board
- Automatic sync screen: Gmail-only, Calendar-only, or both (toggles,
  both on by default; connect requests only the ticked read-only
  scopes); connect once and the server syncs hourly on its own —
  new title+date items save to the board and a push notification
  goes out, even when nobody opens the app — plus a silent
  auto-sync on app open (throttled to once per 30 minutes, toast
  only when something new lands; the home Sync button hides once both sources are connected,
  and when only one is connected home shows e.g. "✓ Calendar
  connected" plus a Connect Gmail button). Sync now is the
  manual check; both auto-save dates and reminders from the ticked sources
  (Gmail: last 30 days, meaningful only; already-extracted message ids are remembered and skipped, at most 10 new messages extract per sync and hourly sync yields AI quota to photo reads, so snapping an invite is never starved by the inbox; Calendar events parse directly with no AI call — bills/payment due, school deadlines/forms, appointments, RSVP/sign-ups, deliveries needing action, real coupons only (earned dollar cash/rewards — kept with a check-by date when the email states no expiry — or a coupon/code 40%+ / $-off with expiry; store-credit promos skipped and auto-deleted), real applied-job interviews/action-required with company + date; sales/promos/newsletters/holiday notes, job alerts/opportunities, build/deployment/GitHub/Render mail and trade confirmations skipped and existing such clutter auto-deleted any date, strictly today/future dates, past synced items auto-delete daily, per-source found/kept/skipped logged server-side and last-sync added/skipped shown in Settings;
  Calendar: all upcoming events in the next 365 days, paginated) that
  have a title + valid date (duplicates already on the board skipped,
  "Added ✓" list with Undo per item); items missing a title or date
  stay as Add/Dismiss confirm cards
  (needs Google OAuth env vars; see `docs/google-sync-setup.md`)
- Cross-phone sync via the backend API, with offline fallback
- Shopping list (🛒): shared household groceries reusing board items
  (`shopping` category, no date, no reminders, kept off Today/This week).
  Quick-add name + qty, assign a buyer, check off when bought; frequent
  staples as one-tap chips (milk, eggs, bread, rice, dal, oil, soap,
  detergent…; bought items join the chips); snap a photo of an empty
  item/receipt and AI reads the item (title+date reads auto-save with
  Undo). "Remind me to check" lets you pick multiple days + a time and
  creates one "Check what's finished at home" item per selected day
  (no duplicates) so the existing
  day-before + 30-minutes-before email/push reminders nudge the household.
  Rows are simple (left ☐ checkbox marks bought directly and moves
  the item to Bought, ☑ there moves it back; ✏️ edits, 🗑 deletes;
  name/qty, buyer small); the board home shows a compact
  "To buy" preview (top 3 + count, tap opens Shopping) and always
  shows the Later section for events after this week; bought items stay
  collapsed under "Bought (n)" with a Clear bought button, and bought
  items auto-delete a day after being checked off; tapping a row
  expands buyer chips
- Routines (🔁, collapsed section on Board home): daily/weekly
  medicine, vitamins, pregnancy care, kids' habits and other habits,
  per person, with a time and optional phone-notification reminder
  (push only, once per scheduled day at/after the time, skipped once
  ticked). Tick today on any family phone; streak counts consecutive
  scheduled days ticked. Templates: Medicine / Vitamin / Pregnancy /
  Kids / Habit prefill the add form. Member renames carry routines
  over; removed members' routines fall back to Everyone
- Voice commands (🎤 on Board/Add/Shopping, Web Speech API):
  "add milk", "add eggs to shopping", "remind tomorrow 9" go through
  the same AI text extraction (auto-save when confident, confirm
  otherwise); "what's due today" and "shopping list" are answered
  locally by toast + speech. iPad/iPhone Safari recognition is
  unreliable (single-shot mode there, 15s no-result timeout), so any
  unsupported/blocked/failed attempt falls back in place to keyboard
  dictation: tap the field, tap the keyboard 🎤, dictate, tap Add —
  same command handling. Photo/paste always works too
- Phone notifications (web push/VAPID): Settings → Enable phone
  notifications; pop-ups day before + 30 minutes before alongside email (morning of when no time is set).
  iPhone needs Add to Home Screen first (see
  `docs/push-notifications-setup.md`; VAPID keys auto-generated and
  persisted by the backend, env vars optional overrides)

## Tech stack

- **Frontend:** React + TypeScript PWA (installable, no app store), Vite
- **Backend:** Java 25 + Spring Boot 4.2.1 REST API, Spring Security, Jackson 3
- **API contract:** contract-first OpenAPI 3.0.3 (Swagger) in `docs/openapi.yaml`,
  served with Swagger UI at `/swagger-ui/index.html`
- **Database:** PostgreSQL with Spring Data JPA / Hibernate
- **Hosting:** Vercel (frontend), Render (backend + database), free tiers

## Architecture

![SnapNudge architecture diagram](docs/assets/snapnudge-architecture-diagram.png)

Family devices open the React/TypeScript PWA hosted on Vercel. The PWA calls the Java 25 / Spring Boot 4.2.1 REST API on Render, which stores shared family data in Render PostgreSQL and integrates with Google Gemini, read-only Gmail/Google Calendar APIs, Resend email, Web Push notifications, and Google Maps links. Voice is converted to text by the browser/device; only the transcript is sent for AI extraction.

The backend uses a traditional layered Spring architecture:

```text
Controller -> Service -> Repository -> PostgreSQL
     |           |
   DTOs       business rules
```

Controllers handle HTTP only. Services own business rules and external
integrations. Repositories are Spring Data JPA interfaces. DTOs cross
the API boundary; JPA entities are not returned directly. Endpoint and
DTO changes start in the contract-first OpenAPI file, then code and
tests are updated to match. See `AGENTS.md` and `docs/spec/` for the
working rules and product/architecture specifications.

## Repository structure

```
frontend/   React PWA (src/App.tsx screens, src/api/client.ts API client)
backend/    Java 25 / Spring Boot API
            (controller / service / repository / dto / model / config)
docs/       OpenAPI contract, specs, deployment and setup guides
AGENTS.md   Public-repository and development rules for coding agents
```

## Run locally

Backend (needs Postgres; see `backend/src/main/resources/application.yml`):

```bash
cd backend
DATABASE_URL=jdbc:postgresql://localhost:5432/familyboard \
DB_USER=familyboard DB_PASSWORD=secret ./mvnw spring-boot:run
```

Frontend:

```bash
cd frontend
npm install
npm run dev
```

The frontend talks to the live API by default; override with
`VITE_API_BASE=http://localhost:8080/api`.

## API

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/families` | Create family (`{name, members: [names], recoveryEmail?}` — at least one member), returns invite/login code + members |
| GET | `/api/families/{familyId}` | Family + members (pre-members boards migrate names from their items/photos) |
| PATCH | `/api/families/{familyId}/members` | Add/remove/rename members (`{members, renames}`; renames carry items/photos, removed → Everyone) |
| GET | `/api/families/join/{code}` | Log in / join with family code; returns a device access token |
| POST | `/api/families/{familyId}/invite-code/rotate` | Replace the family code if it was shared with the wrong person |
| POST | `/api/families/recover` | Email a forgotten family code to the recovery address on file |
| PATCH | `/api/families/{familyId}/recovery-email` | Set or clear the recovery email |
| POST | `/api/families/{familyId}/home-handoff` | Mint one-time Home Screen handoff token (7-day expiry, hash stored) |
| POST | `/api/home-handoff/redeem` | Redeem handoff token once → family (installed app opens board, no code) |
| GET | `/api/families/{familyId}/items` | List board items |
| POST | `/api/families/{familyId}/items` | Add item |
| PATCH | `/api/families/{familyId}` | Rename board/family (`{name}`) |
| PATCH | `/api/items/{id}` | Edit item fields (absent keys keep value, blank clears optional; date/time move re-arms reminders) |
| PATCH | `/api/items/{id}/assign` | Assign members (comma-separated `assignedTo`, or `Everyone`) |
| PATCH | `/api/items/{id}/done` | Toggle done |
| DELETE | `/api/items/{id}` | Delete item |
| POST | `/api/extract/photo` | AI extraction draft from photo/screenshot (Gemini) |
| POST | `/api/extract/text` | AI extraction draft from pasted text (Gemini) |
| POST | `/api/families/{familyId}/google/connect-link` | Create a one-time Google OAuth connect link for one member (authenticated) |
| GET | `/api/google/connect?token=` | Consume the one-time link and start Google OAuth (only the selected sources, read-only; each member connects their own account) |
| GET | `/api/google/callback` | OAuth callback; stores refresh token + granted sources on that member's connection server-side, redirects to `/?google=connected&familyId=…` so the app lands back on that board even across the old/new domains |
| POST | `/api/families/{familyId}/google/sync` | Dates and reminders from every member connection's selected sources (`{sources:[...]}`, default granted; deduped across members; frontend auto-saves title+date items, with Undo) |
| POST | `/api/families/{familyId}/google/sync-result` | Record how many items a phone sync added, overall and per connection |
| POST | `/api/families/{familyId}/google/disconnect` | Disconnect one member's Google (`{connectionId}`; no body = everyone): revoke + delete that connection only |
| GET | `/api/push/public-key` | VAPID public key for PushManager.subscribe (auto-generated + persisted in DB when env unset) |
| POST | `/api/push/subscribe` | Save a device push subscription for a family (upsert by endpoint) |
| POST | `/api/push/unsubscribe` | Remove a device push subscription by endpoint |
| GET/PUT/DELETE | `/api/families/{id}/photos[/{person}]` | Family member avatar photos (small JPEG data URL per person) |
| GET/POST | `/api/families/{familyId}/routines` | List / add routines (`{title, person, kind, schedule: daily\|weekly, daysOfWeek?, time?, reminder}`) |
| PATCH | `/api/routines/{id}` | Edit routine (streak/last tick preserved; schedule/time change re-arms reminder) |
| PATCH | `/api/routines/{id}/tick` | Tick/untick a routine for a day (`{date}` = phone's local today); updates streak |
| DELETE | `/api/routines/{id}` | Delete routine |
| POST | `/api/feedback` | Send a help/suggestion message to the server-configured `FEEDBACK_TO` address (`{message, name?, email?}`) |

## Privacy

- Plain-language Privacy & Terms are in the app: linked on the start
  screen and under Settings → Privacy & Terms (what is stored,
  read-only Gmail/Calendar, AI extraction, no ads/selling data,
  deleting data, best-effort reminders, contact via
  Settings → Comments or suggestions).
- Kids: first names/nicknames only, no birthdates in v1.
- No ads, no selling data.
- Source images are sent to Google Gemini only to extract the date and reminder;
  this is disclosed in the app at the upload button. Images are not stored.
- Gmail/Calendar sync is read-only and per-source: families tick
  Gmail only, Calendar only, or both, and only those scopes
  (`gmail.readonly` / `calendar.readonly`) are requested and read.
  Confident sync items (title + date) auto-save to the board with Undo
  and duplicates are skipped; mail/events themselves are not stored. The
  Google refresh token and granted sources stay server-side and are
  never returned in API responses.
- Voice: speech recognition runs in the browser (the browser vendor
  may process the audio); only the transcript is sent to our AI
  extraction, like pasted text. Shopping photos follow the same rule
  as notice photos: sent to Gemini only to read the item, not stored.
- Push subscriptions (endpoint + keys) are stored per family only to
  deliver reminders; dead subscriptions are deleted automatically.
  Notification permission is asked only when a family member taps
  Enable phone notifications.
- Secrets live in environment variables only, never in git.

## Roadmap

- [x] Real AI photo extraction (Google Gemini Flash-Lite models, server-side; backend needs `GEMINI_API_KEY`. Photo + pasted text, auto-save when confident with Undo, confirm otherwise, manual fallback if AI is unavailable)
- [x] Email recovery for forgotten family codes (code emailed via Resend; backend needs `RESEND_API_KEY`, optional `MAIL_FROM` with a verified sender domain). Email login still planned.
- [x] Live Gmail + Google Calendar sync (read-only OAuth, connect once then hourly server-side sync with push notification on new items (works with the app closed) + silent auto-sync on app open throttled to 30 minutes, auto-save title+date items with duplicate skipping (Undo on manual/on-open sync), Add/Dismiss confirm for the rest, Disconnect in Settings; backend needs `GOOGLE_CLIENT_ID`/`GOOGLE_CLIENT_SECRET`, setup in `docs/google-sync-setup.md`)
- [x] Email reminders (day before + 30 minutes before a timed item, morning of when no time is set; emailed via Resend to the family recovery address; checked every minute, each reminder sent once)
- [x] Push reminders (web push/VAPID + service worker, day before + 30 minutes before alongside email; VAPID keypair auto-generated once and persisted in DB, env vars optional overrides; see `docs/push-notifications-setup.md`. iPhone: Add to Home Screen first)
- [ ] Verify custom sending domain so recovery emails reach all families
      (step-by-step: `docs/domain-email-setup.md`; do after thorough testing)
- [ ] Beta with 10 families; watch week-2 second-notice rate
- [x] Shared household shopping / groceries list: quick-add + qty,
      frequent-item chips (bought items join the chips), snap an empty
      item/receipt for AI extraction, assign a buyer, check off when
      bought; "Remind me to check" multi-day weekly-check items
      (one per selected day, deduped) ride the existing email/push reminders
- [x] Voice commands (Web Speech API): "add milk, remind tomorrow 9"
      parsed by the same AI extraction (auto-save when confident,
      confirm otherwise); "what's due today" / "shopping list" answered
      locally with speech. iOS Safari recognition is spotty — photo and
      paste remain the reliable paths there
- [ ] Budget tracking: amounts already captured from bills (Gmail sync /
      screenshot extraction), receipts and voice ("spent 40 on
      groceries") roll up into a monthly view — spent vs. a monthly
      limit the household sets, by category, due vs. paid. No bank
      login: cash spending only counts when added by voice/photo/manual
- [ ] Full in-app price compare: shopping search API showing prices,
      delivery/pickup options and the cheapest pick inside SnapNudge

## Status

Deployed end to end: create family → add item → assign → synced across
reloads/phones.
