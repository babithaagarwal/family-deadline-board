# Architecture specification

## Target stack

| Area | Target |
| --- | --- |
| Frontend | React + TypeScript installable PWA |
| Frontend hosting | Vercel |
| Backend language/runtime | Java 25 |
| Backend framework | Spring Boot 4.2.x, Spring Web MVC |
| Persistence | Spring Data JPA with Hibernate |
| Database | PostgreSQL on Render |
| Backend hosting | Render |
| JSON | Jackson 3 |
| API contract | Contract-first OpenAPI 3.0.3 (Swagger) at `docs/openapi.yaml` |
| AI extraction | Google Gemini structured extraction |
| Google integration | OAuth 2.0, read-only Gmail API and Google Calendar API |
| Push | Web Push with VAPID |
| Email | Resend HTTP API |
| Maps | Location links to a maps application |
| Source control | GitHub |

The frontend and backend deploy separately. A change is not live until the relevant deployed half has been verified.

## System context

```text
Family devices
  -> React/TypeScript PWA on Vercel
  -> HTTPS JSON API
  -> Spring Boot backend on Render
  -> PostgreSQL on Render

Spring Boot backend also integrates with:
  -> Google Gemini for structured extraction
  -> Google OAuth, Gmail API, and Calendar API (read-only)
  -> Web Push services using VAPID
  -> Resend for email
```

Browser/device speech recognition converts voice to text. The backend receives the transcript and sends text or image content to Gemini only as required for extraction.

Phone/browser local storage is only a cache and saved-session convenience. Shared board data lives in PostgreSQL.

## Backend layering

Backend code follows traditional Spring layering:

```text
Controller -> Service -> Repository -> PostgreSQL
```

### Controller layer

Controllers are thin HTTP adapters. They:

- Declare routes from `docs/openapi.yaml`.
- Bind path, query, header, and request DTO values.
- Apply HTTP-level validation annotations where appropriate.
- Call exactly the service operation needed for the request.
- Return response DTOs and contract-defined status codes.

Controllers must not:

- Inject or call repositories.
- Contain business rules, sync filtering, reminder logic, extraction normalization, or persistence coordination.
- Return JPA entities.
- Build ad hoc error bodies that differ from the OpenAPI contract.

### Service layer

Services own application behavior. They:

- Enforce product rules and ownership/board-membership checks.
- Define transaction boundaries with `@Transactional` where multiple writes must succeed or fail together.
- Coordinate repositories and external integrations.
- Map entities to response DTOs, directly or through dedicated mappers.
- Throw typed application exceptions for not-found, validation, conflict, and external-service failures.
- Keep scheduled jobs and sync workflows in services, not controllers.

Examples of service responsibilities include board/family management, board items, routines, member photos, push subscriptions, Google sync, extraction, reminders, recovery email, and feedback.

### Repository layer

Repositories are Spring Data JPA interfaces. They:

- Provide CRUD and derived/custom queries.
- Stay focused on persistence access.
- Use explicit query methods when derived names become unclear.

Repositories must not call services, controllers, external APIs, or contain product workflow decisions.

### Model/entity layer

JPA entities represent persistence state. They:

- Map to PostgreSQL tables and columns.
- Hold persistence invariants that belong to the stored record.
- Keep secret fields server-side only.

Entities must not be returned directly from controllers or serialized as API responses. Public fields on entities do not make them DTOs.

### DTO layer

DTOs define the API boundary and must match `docs/openapi.yaml`. They:

- Use request DTOs for create/update/action inputs.
- Use response DTOs for board, item, routine, sync, push, extraction, and error outputs.
- Avoid exposing tokens, internal JSON storage columns, reminder bookkeeping, seen-message lists, and other server-only fields.
- Prefer immutable record DTOs where practical.
- Include validation constraints that match the contract.

### Configuration and exception handling

- Configuration classes wire CORS, Jackson, scheduling, HTTP clients, and infrastructure beans.
- A global exception handler maps typed exceptions and validation failures to the contract error shape.
- Unexpected exceptions return a generic server error without leaking stack traces, secrets, SQL, tokens, or personal content.

## Frontend architecture

- The PWA is the only user interface; there is no separate native app requirement.
- API calls go through a typed client whose request/response types match `docs/openapi.yaml`.
- The frontend must not invent fields that are absent from the contract.
- Local storage may cache the last board/session for resilience, but the backend remains the source of truth for shared data.
- Installed/Home Screen mode and browser mode must both work. A valid handoff or saved session should avoid asking for the family code again.
- Creating, joining, or redeeming a handoff issues a hashed-at-rest family access token. Spring Security authenticates it as a Bearer credential and the service layer checks it belongs to the requested family; a family id alone never authorizes access.
- Browser redirects that cannot send an Authorization header, such as Google OAuth connect, use short-lived single-use link/state tokens instead of exposing the access token.
- Voice capture uses Web Speech API where available and keyboard-dictation/typing fallback where it is not.
- Photo capture supports multiple images and sequential processing with confirmation for unsure results.

## API architecture

- `docs/openapi.yaml` is contract-first source of truth.
- JSON is the API media type unless the contract explicitly defines another type.
- DTO field names in code, frontend types, tests, and OpenAPI must match exactly.
- Breaking changes require an intentional contract update, migration plan, and compatibility decision.
- Error responses use one consistent shape defined in the contract.
- List endpoints must define ordering. Board items and routines require deterministic ordering for stable UI display.

See [`api-contract.md`](api-contract.md) for the change process.

## Persistence architecture

- PostgreSQL stores shared boards, members, items, shopping state, routines, photos, Google connections, push subscriptions, reminder state, and handoff tokens.
- Hibernate schema update may be used only within the limits approved for the current deployment stage. Before broad public launch, schema changes should move to versioned migrations with rollback planning.
- Wrapper boolean types or explicit defaults must be used where legacy rows may contain nulls.
- Unique constraints protect one photo per board/person, one Google connection per board/member, one Google account per board, and one push subscription per endpoint.
- Cleanup jobs remove expired bought shopping items, past synced clutter, and expired handoff tokens according to product rules.

See [`data-model.md`](data-model.md) for entity invariants.

## External integrations

### Gemini extraction

- Extraction requests use a structured schema and deterministic post-validation.
- The service layer owns prompts, model fallback order, retry policy, quota protection, confidence handling, and normalization.
- Model output is untrusted input. Dates, times, categories, people, hosts, and coupon eligibility are validated in code.
- Background sync extraction must yield to interactive user extraction when quota is constrained.

### Google OAuth, Gmail, and Calendar

- OAuth requests only the read-only scopes for selected sources.
- Each member has a separate connection record, token, source selection, seen-message set, and last-sync state.
- Calendar events are parsed deterministically where possible; Gmail messages use meaningful-only filtering before and after extraction.
- Sync deduplicates across members and against existing board items.
- Disconnect revokes/clears only the selected member connection where provider support allows.

### Web Push and email

- Push subscriptions are stored per board/device endpoint.
- VAPID keys come from environment configuration or a persisted server-side key record; private keys never leave the backend.
- Reminder services decide when to send; push/email services only deliver.
- Email is used for recovery, reminders, and feedback through Resend. Sender/domain limitations must be documented in deployment notes, not hidden in product copy.

## Security boundaries

- Family codes, handoff tokens, OAuth refresh tokens, VAPID private keys, API keys, and database credentials are secrets.
- Secrets live in environment variables or provider secret stores, never in the repository.
- One-time handoff tokens are stored only as hashes and expire quickly.
- Refresh tokens, seen-message identifiers, internal JSON columns, and reminder bookkeeping are never serialized in API responses.
- Logs must not contain secrets, full email bodies, full source notices with personal details, or authorization headers.
- CORS allows only approved frontend origins.
- Input validation bounds text, dates, times, categories, image payloads, and photo payloads.
- Public documentation and tests use generic examples only.

## Reliability and cost constraints

- Free-tier hosting may sleep or rate-limit. The UI should show reconnecting/syncing states honestly and retry safely.
- Hourly sync and reminder jobs must be idempotent.
- AI calls require caps, deduplication, and seen-message tracking to protect quota.
- No paid service, domain, SMS/WhatsApp channel, or analytics dependency may be added without explicit maintainer approval after cost is explained.
- Database expiry or free-tier limits must be tracked as operational risks with a migration plan before data loss can occur.

## Architecture acceptance criteria

- No controller injects or calls a repository.
- No controller returns a JPA entity.
- Every endpoint and DTO matches `docs/openapi.yaml`.
- Business rules live in services and are unit-tested there.
- Repositories contain persistence access only.
- Java 25 and Spring Boot 4.2.x are used in build and Docker runtime.
- Jackson 3 packages are used for JSON code; Jackson annotations remain only where Jackson 3 intentionally keeps them.
- Live frontend and backend behavior are verified separately after deployment.
