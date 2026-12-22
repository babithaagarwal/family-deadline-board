# Data model specification

## Purpose

This document defines the conceptual persistence model for SnapNudge. Exact table and column names may follow JPA naming conventions, but entity responsibilities, invariants, and privacy boundaries must match this spec and the OpenAPI DTO contract.

Public examples use generic labels only: `Example Family`, `Member One`, `Member Two`, and `owner@example.com`.

## General rules

- PostgreSQL is the source of truth for shared board data.
- JPA entities are internal persistence objects and are never returned directly by controllers.
- DTOs expose only client-needed fields.
- Secret and server-only fields are never serialized, logged, documented with real values, or included in examples.
- Board-scoped records must carry a board/family identifier and service-layer checks must prevent cross-board access or mutation.
- Dates and times are stored in types that preserve the intended local date/time semantics for household reminders. Reminder jobs must document timezone handling.
- Legacy nullable boolean columns require wrapper types or explicit defaults so old rows cannot crash reads.
- Cleanup jobs must be idempotent and must not delete dated board history unless a product rule explicitly requires it.

## Entities

### Family board

Represents one household board.

Conceptual fields:

- `id`: UUID primary key.
- `name`: display name, such as `Example Family`.
- `inviteCode`: private join code. Treat as a secret; never log or publish examples with real values.
- `recoveryEmail`: optional email for code recovery, such as `owner@example.com` in examples.
- `members`: ordered member display names managed explicitly by the board. Creator is first.
- `googleLastSyncAtMillis`: last completed sync timestamp for board-level display, when applicable.
- `googleLastGmailAdded`: last Gmail added count, nullable when Gmail was not part of the sync.
- `googleLastCalendarAdded`: last Calendar added count, nullable when Calendar was not part of the sync.

Server-only or legacy fields may include stored member JSON, migration flags, legacy Google token/source fields, and legacy seen-message JSON during migration. These must not appear in DTOs.

Invariants:

- Invite code is unique.
- Member names are normalized, non-blank, deduplicated, and length-bounded.
- Members are not inferred from board items.
- Renaming or removing a member updates or safely remaps related items, routines, photos, and Google connections according to service rules.
- Recovery email is normalized and validated before storage.

### Board item

Represents a dated board item or a shopping-list item.

Conceptual fields:

- `id`: UUID primary key.
- `familyId`: owning board.
- `title`: exact item/event title, length-bounded.
- `person`: member name or `Everyone`.
- `hosts`: host/organizer names exactly as sourced, nullable.
- `category`: `school`, `appointment`, `bill`, `coupon`, `signup`, `event`, `shopping`, or `other`.
- `date`: local date; nullable for shopping items.
- `time`: local time; nullable for untimed items.
- `location`: optional place/address text supplied by the household or source.
- `amount`: optional amount text.
- `actionNeeded`: optional next action.
- `assignedTo`: member name, comma-separated member names, or `Everyone`.
- `done`: completion state.
- `doneAt`: completion timestamp, nullable.
- `sourceText`: bounded source excerpt used for extraction review/debugging.
- `source`: `gmail`, `calendar`, or null/manual.
- `sourceMember`: board-member name whose Google account a synced item came from (name only, never an email address); nullable for manual/photo/voice and older items.
- `confidence`: extraction confidence when applicable.

Server-only reminder fields track whether day-before, morning-of, and 30-minutes-before reminders were sent. These fields must not be exposed as client-editable DTO fields.

Invariants:

- Title is required and non-blank after trimming.
- Non-shopping items require a valid date unless the contract explicitly allows another state.
- Shopping items may have no date/time and do not receive dated reminders.
- Hosts remain separate from `person` and `assignedTo`.
- Editing date/time re-arms relevant reminders.
- Bought shopping items are auto-deleted after one day.
- Past synced clutter may be cleaned up; manual dated history is not deleted by shopping cleanup.

### Routine

Represents a recurring daily or weekly routine.

Conceptual fields:

- `id`: UUID primary key.
- `familyId`: owning board.
- `title`: routine name.
- `person`: member name or `Everyone`.
- `kind`: `medicine`, `vitamin`, `pregnancy`, `kids`, `habit`, or `other`.
- `schedule`: `daily` or `weekly`.
- `daysOfWeek`: weekly ISO day numbers, Monday through Sunday, stored in a bounded normalized form.
- `time`: optional local reminder time.
- `reminder`: whether reminders are enabled.
- `lastDoneDate`: last scheduled day ticked.
- `streak`: consecutive scheduled days ticked.
- `lastReminderDate`: last day a reminder was sent.

Invariants:

- Title is required and length-bounded.
- Weekly routines require at least one valid day.
- Editing preserves streak and last-done history.
- Changing schedule or time clears/re-arms the current reminder state as needed.
- Tick/untick applies only to a scheduled day and updates streak deterministically.

### Member photo

Represents one member avatar or family board photo.

Conceptual fields:

- `id`: UUID primary key.
- `familyId`: owning board.
- `person`: member name or a reserved family-photo key.
- `photo`: bounded image data URL or stored image reference.

Invariants:

- One photo per board/person.
- Image type and size are validated and bounded.
- Photos are shared only with board members through the API.
- Public docs/tests must not contain real photos.

### Google connection

Represents one member's read-only Google connection.

Conceptual fields:

- `id`: UUID primary key.
- `familyId`: owning board.
- `memberName`: board member who connected the account.
- `googleAccount`: account identifier/email when the provider reveals it; treat as personal data.
- `refreshToken`: server-only secret.
- `sources`: granted sources, `gmail`, `calendar`, or both.
- `gmailSeenIds`: bounded server-only list/set of processed Gmail message identifiers for this account.
- `lastSyncAtMillis`: last completed sync time.
- `lastGmailAdded`: last Gmail added count.
- `lastCalendarAdded`: last Calendar added count.

Invariants:

- One connection per board/member.
- The same Google account must not be connected twice to the same board under different members.
- Disconnect affects only the selected member.
- Refresh tokens and seen-message identifiers never appear in DTOs, logs, docs, or examples.
- Seen-message storage is capped; version markers needed for one-time filter resets must survive cap trimming.

### Push subscription

Represents one browser/device Web Push subscription.

Conceptual fields:

- `id`: UUID primary key.
- `familyId`: owning board.
- `endpoint`: unique push endpoint.
- `p256dh`: subscription public key material.
- `auth`: subscription auth secret.

Invariants:

- Endpoint is unique.
- Subscriptions returning gone/not-found from the push provider are removed.
- Subscription secrets are used only for delivery and are not exposed in DTOs beyond what the subscribing client already supplied.

### Home Screen handoff token

Represents a one-time browser-to-Home-Screen login handoff.

Conceptual fields:

- `id`: UUID primary key.
- `tokenHash`: SHA-256 hash of the one-time token.
- `familyId`: board to open after redemption.
- `expiresAtMillis`: expiry timestamp.
- `usedAtMillis`: redemption timestamp, nullable.

Invariants:

- Raw token is never stored.
- Token is short-lived and single-use.
- Expired and used tokens are cleaned up.
- Creating a new handoff invalidates or supersedes stale unused handoffs for the same board/device flow as defined by the service.

### VAPID keys

Represents server Web Push signing keys when not supplied by environment configuration.

Conceptual fields:

- `id`: singleton identifier.
- `publicKey`: public VAPID key safe to send to clients.
- `privateKey`: server-only secret.

Invariants:

- Private key never leaves the backend.
- Rotating keys invalidates existing subscriptions and requires a migration/re-subscribe plan.

## Relationships

```text
Family board
  -> Board items
  -> Routines
  -> Member photos
  -> Google connections (one per member)
  -> Push subscriptions
  -> Home Screen handoff tokens
```

Members are board-managed display identities. A future normalized member table may replace stored member lists, but API DTOs and product behavior must remain contract-compatible unless intentionally changed.

## Privacy classification

| Data | Classification | Handling |
| --- | --- | --- |
| Board name, member display names | Household-private | Visible only to board members; generic in public examples. |
| Board items, shopping, routines | Household-private | Shared within the board only. |
| Source text | Sensitive household content | Bound length, avoid logging, expose only where the product needs review context. |
| Recovery email, Google account | Personal data | Never publish real values; use `owner@example.com` in examples. |
| Invite/family code | Secret | Share only with intended members; never log or commit. |
| Family access token | Secret | Bearer credential for board operations; store only its hash and return it only when establishing a session. |
| OAuth refresh token | Secret | Server-side only; never serialize or log. |
| Seen Gmail identifiers | Server-only metadata | Cap, protect, and never expose in DTOs. |
| Push endpoint/keys | Device/subscription data | Use only for delivery; remove stale subscriptions. |
| Handoff raw token | Secret | Store hash only; expire quickly; single-use. |
| VAPID private key | Secret | Backend only. |

## Retention and cleanup

- Bought shopping items: delete after one day.
- Past synced clutter: clean up during maintenance/sync according to meaningful-only rules.
- Expired handoff tokens: delete during maintenance or redemption checks.
- Stale push subscriptions: delete when the provider reports them gone.
- Seen Gmail identifiers: cap per connection while preserving required version markers.
- Board deletion, member removal, and account/data export are not defined by this spec unless added to the product and API specs first.

## Migration rules

- Schema changes must be reviewed for existing production rows, nullability, defaults, unique constraints, and rollback.
- Data migrations must be idempotent where practical.
- Legacy single-connection Google data must migrate to per-member connection records without requiring reconnect when a safe mapping exists.
- Before broad public launch, replace implicit schema update with versioned migrations and tested rollback/forward-fix procedures.
