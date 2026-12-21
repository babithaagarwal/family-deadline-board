# AGENTS.md

Instructions for AI coding agents and human contributors working in this repository.

## Project

SnapNudge is a family-shared, no-chat board for turning notices, photos, voice notes, email, and calendar events into assigned reminders. It also includes a shared shopping list and recurring routines.

Target stack for the current architecture batch:

- Frontend: React + TypeScript installable PWA, hosted on Vercel.
- Backend: Java 25, Spring Boot 4.2.x, Spring Web MVC, Spring Security, Spring Data JPA, Jackson 3.
- Database: PostgreSQL, hosted with the backend on Render.
- AI extraction: Google Gemini structured extraction.
- Google integration: OAuth 2.0 with read-only Gmail and Google Calendar scopes.
- Notifications: Web Push with VAPID and email through Resend.
- API contract: contract-first OpenAPI 3.0.3 (Swagger) at `docs/openapi.yaml`.

Read the specs before changing behavior:

- [`docs/spec/README.md`](docs/spec/README.md) — spec index and precedence rules.
- [`docs/spec/product.md`](docs/spec/product.md) — product behavior and acceptance rules.
- [`docs/spec/architecture.md`](docs/spec/architecture.md) — system and backend architecture.
- [`docs/spec/api-contract.md`](docs/spec/api-contract.md) — OpenAPI contract-first process.
- [`docs/spec/data-model.md`](docs/spec/data-model.md) — entities, invariants, and privacy boundaries.
- [`docs/spec/development-deployment-verification.md`](docs/spec/development-deployment-verification.md) — build, test, deploy, and live-verification rules.

## Always consider all of these together

Every backend/API change must consider all of the following together —
none of them is optional, and none is done in isolation:

- **Swagger / OpenAPI contract** — `docs/openapi.yaml` (OpenAPI 3.0.3):
  paths, DTOs, status codes, error shapes, and security requirements.
- **Security** — Spring Security: who may call each operation, what token
  is required, and what must never be returned. A family id alone never
  authorizes access.
- **Service code structure** — the traditional layered structure,
  Controller -> Service -> Repository, with DTOs at the API boundary,
  business rules in services, and repositories for persistence only.
  The frontend client and tests must match as well.

The agent must keep everything in line and correct everything that
disagrees, in the same batch: contract, security configuration, backend
code, frontend client, tests, README, and specs. Never leave a known
mismatch for a later batch, and never announce a change as done while
any part still disagrees.

## Public-repository privacy rule

This is a public repository. Never add real personal information to code, tests, docs, screenshots, fixtures, commit messages, or examples. That includes:

- Real personal or family names.
- Real email addresses, phone numbers, home addresses, school names tied to a person, or account identifiers.
- Invite codes, family codes, OAuth tokens, API keys, passwords, private keys, database URLs with credentials, or other secrets.
- Real calendar, email, shopping, health, or routine details.

Use generic examples only, such as `Example Family`, `Member One`, `Member Two`, and `owner@example.com`.

Before pushing, scan the diff for accidental personal data and secrets. If a secret is ever committed, stop, tell the maintainer, and rotate the secret; deleting it from a later commit is not enough.

## Contract-first API rule

`docs/openapi.yaml` is the source of truth for HTTP paths, methods, request DTOs, response DTOs, status codes, and error shapes.

For any endpoint or DTO change:

1. Update `docs/openapi.yaml` first.
2. Update the relevant spec if behavior changes.
3. Implement the backend DTOs and controller/service changes to match the contract.
4. Update the frontend client/types to match the contract.
5. Add or update tests for the contract behavior.
6. Validate the OpenAPI document and run the relevant test suites.

Do not change an endpoint or DTO in code first and document it later. Do not return JPA entities directly from controllers. API request and response objects belong in DTO types at the API boundary.

## Traditional Spring architecture rule

Backend request flow must follow the traditional layered architecture:

```text
HTTP request
  -> Controller
  -> Service
  -> Repository
  -> PostgreSQL
```

Responsibilities:

- **Controller:** HTTP routing, request DTO binding, basic HTTP-level validation, status codes, and response DTO return. Controllers must not call repositories directly.
- **Service:** business rules, authorization/ownership checks, transactions, coordination across repositories, and calls to external integrations.
- **Repository:** Spring Data JPA persistence only. Repositories must not contain product workflow logic.
- **Model/entity:** JPA persistence model. Entities are internal and must not be serialized directly as API responses.
- **DTO:** API boundary objects defined by the OpenAPI contract. Map entities to response DTOs in the service layer or a dedicated mapper.
- **Config:** framework and infrastructure configuration only.
- **Exception handling:** typed application exceptions mapped to the contract error shape in one place.

Keep controllers thin. If a controller needs a repository, add or extend a service instead.

## Product rules that must not regress

- The board is family-shared and has no chat feature.
- Core capture flows are snap/photo, say/voice, type/paste, and sync from Gmail/Calendar.
- Shopping and routines are first-class parts of the product, not add-ons hidden behind unrelated navigation.
- Preserve exact event titles and host/organizer names from source material. Do not shorten a named event to a generic label.
- Hosts are separate from the assigned family member.
- Default owner/assignee is `Everyone` when no member is named. Never guess a specific member.
- Members are managed explicitly. Do not infer board members from extracted items.
- Gmail sync is meaningful-only: future bills/dues, school items, appointments, RSVPs/sign-ups, deliveries needing action, real coupons, and real applied-job action items. Reject sales, newsletters, job alerts, build/deployment mail, trade confirmations, and promotional store-credit mail.
- Real coupons means earned dollar cash/rewards, or a coupon/promo code for a meaningful discount with a stated expiry. Do not invent an expiry date; if only a check-by date is known, label it as check-by.
- Reminders for timed events are one day before and 30 minutes before. Untimed items remind on the morning of the date.
- Every collapsible section starts collapsed by default.
- Menu is family-only: board/member management, family photo, sharing, and how-it-works content.
- Settings holds controls: notifications, Gmail/Calendar sync, recovery email, feedback, privacy/terms, and log out.
- Labels must be self-explanatory. Prefer `Sync Gmail/Calendar`, `Type it`, and `Add to Home Screen`.
- Event locations should be tappable and open in a maps application.
- Edit actions should be available consistently for board items, shopping items, and routines, with one uniform edit affordance.

## AI extraction rules

- Voice-to-text is performed by the browser/device. The backend receives transcript text; Gemini extracts structured fields from text or images.
- Extraction output must follow a structured schema: title, person, hosts, category, date, time, location, amount, action needed, source text, and confidence.
- Confident extractions may auto-save only when the product rules allow it and an undo path exists. Unsure extractions must ask for confirmation.
- Deterministic validation and normalization must backstop model output for dates, times, categories, people, hosts, and coupon rules.
- Protect AI quota with deduplication, seen-message tracking, caps, retries with backoff, and model fallbacks where configured.
- Never send more personal content to an AI or external service than the feature requires.

## Google sync rules

- Request only read-only Gmail and Calendar scopes needed for the selected sources.
- Each board member connects their own Google account. One member connecting or disconnecting must not overwrite or stop another member's connection.
- Synced items appear on the shared board; the underlying mailbox/calendar remains private to the connecting member.
- Deduplicate synced items across members by normalized title and date, with source-specific identifiers where available.
- Disconnect affects only the selected member's connection.
- Refresh tokens and seen-message identifiers are server-side only and must never appear in API responses, logs, docs, or examples.

## Security and configuration

- No secrets in the repository. Use environment variables or the hosting provider's secret store.
- Never log tokens, invite/family codes, recovery codes, private keys, full email bodies, or other sensitive payloads.
- Treat invite/family codes, access tokens, and handoff tokens as secrets. Store access and one-time tokens only as hashes.
- A family id is an identifier, not authorization. Spring Security authenticates the family access token issued by create, join, or handoff redemption; board reads and writes require it.
- Ordinary family responses must not include the family code or access token; return them only when establishing a session.
- Keep CORS restricted to approved frontend origins.
- Validate and bound all user input, including text length, dates, times, categories, image size/type, and photo payloads.
- Do not add paid services, paid domains, SMS/WhatsApp channels, analytics, or other cost-bearing dependencies without explicit maintainer approval. Explain cost first and wait for a clear yes.

## Testing requirements

Tests are required for behavior changes. At minimum:

- Service unit tests for business rules, normalization, assignment, reminders, coupon filtering, routine streaks, and sync deduplication.
- Controller/API tests for status codes, DTO shape, validation errors, and contract compliance.
- Repository or integration tests when queries, mappings, transactions, or database constraints change.
- Frontend tests or type checks when API client types or user flows change.
- OpenAPI validation when `docs/openapi.yaml` changes.

Do not weaken or delete a failing test to make a change pass. Fix the behavior or update the spec and contract deliberately, with the reason recorded in the pull request.

## Deployment and live-verification rules

- Collect related inputs and deploy in one batch where practical. Avoid many small production deployments for one feature.
- Frontend and backend deploy separately. State clearly which half is coded, pushed, deploying, live, or failed.
- A local build, commit, push, or merged pull request does not prove the change is live.
- Before announcing a change, verify it on the exact live frontend URL and, for backend changes, the exact live API behavior the user will exercise.
- If a backend build fails, do not repeatedly redeploy the same failing commit. Read the deploy logs, fix the cause, then deploy the corrected batch.
- After deployment, test the specific flow that changed, not only that the home page loads.
- Keep rollback in mind: know the previous known-good frontend and backend versions before merging a risky batch.

## Change workflow

1. Read this file and the relevant specs.
2. Check current behavior in code and tests before assuming the spec is already implemented.
3. For API changes, update `docs/openapi.yaml` first.
4. Implement the smallest complete change that satisfies the spec.
5. Preserve existing API behavior unless the contract and spec intentionally change it.
6. Run formatting, type checks, unit tests, contract validation, and builds relevant to the change.
7. Review the diff for personal data, secrets, unrelated edits, and generated files that should not be committed.
8. Summarize what changed, what was tested, what is live, and what still needs manual verification.

## Definition of done

A change is done only when:

- The spec and OpenAPI contract match the implemented behavior.
- Controllers call services, services call repositories, and DTOs define the API boundary.
- Tests pass for the affected layers.
- No real personal data or secrets were added.
- Deployment status is stated accurately.
- Live behavior has been verified, or the exact remaining live check is clearly reported.
