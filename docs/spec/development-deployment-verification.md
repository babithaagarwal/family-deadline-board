# Development, deployment, and verification specification

## Target environment

- Java 25.
- Spring Boot 4.2.x.
- Maven build for the backend.
- React + TypeScript PWA frontend.
- PostgreSQL database.
- Frontend hosted on Vercel.
- Backend and PostgreSQL hosted on Render.
- Contract-first OpenAPI 3.0.3 (Swagger) at `docs/openapi.yaml`.

Use generic examples only in code, tests, docs, and fixtures: `Example Family`, `Member One`, `Member Two`, and `owner@example.com`.

## Local development rules

- Read `AGENTS.md` and the relevant files under `docs/spec/` before changing behavior.
- For API changes, update `docs/openapi.yaml` before backend or frontend code.
- Keep backend layering traditional: Controller -> Service -> Repository.
- Do not return JPA entities from controllers; use DTOs.
- Do not commit local environment files, credentials, tokens, database dumps, real screenshots, or personal fixtures.
- Configuration values come from environment variables or provider secret stores. Document variable names and purpose, never real values.

Typical backend configuration categories include:

- Database URL, username, and password.
- Server port.
- Gemini API key.
- Google OAuth client ID and secret.
- Frontend origin/redirect configuration.
- Resend API key and sender configuration.
- VAPID public/private keys when not generated and persisted by the backend.
- `FEEDBACK_TO`: private feedback recipient address. It is deployment
  configuration only and must never be compiled into public source.
- `VAPID_SUBJECT`: Web Push contact URL or `mailto:` value. Use a
  public app URL unless a private contact address is configured.
- `LEGACY_BOARD_NAME` and `LEGACY_MEMBER_ORDER`: optional private
  one-time migration values for an early board. Leave unset for new
  deployments; never put real names in the repository to configure them.

## Build requirements

Backend build must prove:

- Java version is 25.
- Spring Boot version is 4.2.x.
- Jackson 3 is used for JSON code.
- Docker build stage uses a Java 25 JDK image.
- Docker runtime stage uses a Java 25 JRE image.
- Tests run in the build or CI before deployment; production Docker packaging must not be the first time tests execute.

Frontend build must prove:

- TypeScript compiles without errors.
- API client types match `docs/openapi.yaml`.
- Production build succeeds.
- PWA manifest/service-worker behavior remains valid after changes.

## Testing requirements

Tests are required for behavior changes.

### Backend tests

- Service unit tests for business rules:
  - Exact title/host preservation.
  - `Everyone` default assignment.
  - Meaningful-only Gmail filtering.
  - Real-coupon and check-by-date rules.
  - Reminder timing.
  - Routine schedule, tick/untick, and streak logic.
  - Shopping bought cleanup.
  - Google sync deduplication and per-member disconnect.
  - Home Screen handoff expiry and single-use behavior.
- Controller/API tests for:
  - Contract DTO shape.
  - Validation errors.
  - Not-found and conflict errors.
  - Status codes.
  - No entity or server-only field leakage.
- Repository/integration tests when queries, constraints, mappings, or transactions change.
- Extraction tests with generic fixtures only.

### Frontend tests and checks

- Type check and production build.
- Component or flow tests for changed screens where the test setup supports them.
- Manual phone-sized verification for layout-sensitive changes.
- Collapsed-by-default behavior for new or changed collapsible sections.
- Edit affordance consistency across board, shopping, and routines.

### Contract checks

- Validate `docs/openapi.yaml` with an OpenAPI validator.
- Confirm examples are generic and secret-free.
- Confirm backend DTOs and frontend types match the contract.
- Confirm error shape and status codes match implementation.

## Privacy and secret checks before push

Review the full diff before committing or pushing. Check for:

- Real personal or family names.
- Real emails, addresses, phone numbers, school details, calendar/email content, shopping details, health details, or photos.
- Invite/family codes, handoff tokens, OAuth tokens, API keys, private keys, passwords, or credential-bearing URLs.
- Generated files containing local paths, environment values, or personal examples.
- Unrelated edits that should be split or removed.

If a secret is committed, stop and rotate it. Removing the secret in a later commit does not make it safe.

## Batched deployment rule

Collect related inputs and deploy one batch where practical.

- Do not make many small production deployments for one feature or fix set.
- Separate frontend-only, backend-only, and full-stack batches clearly in the pull request summary.
- If frontend and backend must change together, define compatibility during the deployment window.
- If a deployment fails, read logs and fix the cause before redeploying. Do not repeatedly redeploy the same failing commit.
- Know the previous known-good version and rollback path before merging risky changes.

## Deployment status language

Use precise status terms:

- **Coded:** implemented locally, not necessarily pushed.
- **Pushed:** available on a branch or pull request.
- **Merged:** included in the main branch.
- **Deploying:** provider build/release is in progress.
- **Live-verified:** the exact deployed user flow was exercised successfully.
- **Failed:** deployment or live verification failed; state the observed error and next fix.

Never say a change is live based only on a local build, commit, push, merge, or provider “deploy started” message.

## Live-verification checklist

After deployment, verify the exact flow that changed.

### Frontend changes

- Open the live frontend URL in a fresh browser context where practical.
- Confirm the changed screen, label, collapse state, edit action, or navigation behavior.
- Test phone-sized layout.
- If Home Screen behavior changed, test browser mode and installed/Home Screen mode separately.
- Confirm no stale cached version is being mistaken for the new deployment.

### Backend changes

- Confirm the backend deployment finished successfully.
- Exercise the changed endpoint through the live frontend flow or a safe API check that does not expose secrets or mutate real household data unexpectedly.
- Confirm response DTO shape and status codes match `docs/openapi.yaml`.
- Confirm error cases return the contract error shape.
- For sync/reminder jobs, verify idempotence and last-sync/reminder state where visible.

### Full-stack changes

- Verify frontend and backend halves separately, then together.
- Test create/read/update/delete or the specific changed workflow end to end.
- Test at least one failure path, such as validation, not found, provider unavailable, or duplicate sync item.
- State any flow that could not be verified and why.

## Operational risks

- Free-tier backend sleep can delay sync and reminders. The UI and status messages must be honest about reconnecting or delayed state.
- Free-tier database expiry or limits require a migration plan before data loss.
- AI quota exhaustion must degrade to confirmation/retry messaging, not silent data loss.
- Google OAuth publishing/verification state affects whether refresh tokens persist for beta users. Document the current state in deployment notes without exposing client secrets.
- Email sender/domain restrictions affect recovery, reminder, and feedback delivery. Verify delivery after sender changes.
- Push subscriptions can become stale when browsers, devices, or VAPID keys change.

## Cost rule

Do not add paid hosting, paid domains, SMS/WhatsApp messaging, paid email tiers, analytics, or other cost-bearing services without explicit maintainer approval. Before asking, explain:

- What the service does.
- Why the free option is insufficient.
- Expected recurring and per-message/per-user cost.
- What happens if the service is not added.

## Pull request summary requirements

Every pull request or deployment batch summary should state:

- User-visible behavior changed.
- Spec and OpenAPI files updated.
- Backend layering impact: controller, service, repository, DTO, entity, config.
- Tests run and results.
- Deployment halves affected: frontend, backend, database, or configuration.
- Live-verification steps completed or still required.
- Risks, rollback path, and any manual maintainer action needed.

## Definition of done

A batch is done only when:

- Specs and `docs/openapi.yaml` match implementation.
- Tests and builds pass.
- Privacy/secret diff review is complete.
- Deployment status is accurate.
- The exact live flow is verified, or the remaining verification is explicitly reported.
