# API and OpenAPI contract specification

## Contract location

The canonical HTTP API contract is:

```text
docs/openapi.yaml
```

The contract is written in OpenAPI YAML and may be rendered with Swagger UI or another OpenAPI viewer. The YAML file remains the source of truth even when a rendered view exists.

## Contract-first rule

Update the contract before changing endpoint or DTO code.

Required order for an API change:

1. Update `docs/openapi.yaml` with paths, methods, parameters, request DTOs, response DTOs, status codes, and errors.
2. Update product/architecture/data specs if behavior or invariants change.
3. Validate the OpenAPI document.
4. Implement or update backend DTOs, controllers, services, and exception mapping.
5. Update frontend API client types and call sites.
6. Add or update backend and frontend tests.
7. Deploy in one batch and verify the live endpoint and user flow.

Do not merge code that implements an undocumented endpoint, field, status code, or error shape.

## What the contract must define

For every operation, `docs/openapi.yaml` must define:

- Path and HTTP method.
- Operation summary and stable `operationId`.
- Path, query, and header parameters with types and required/optional status.
- Request body DTO schema when a body exists.
- Success response DTO schema and status code.
- Error responses for validation, not found, conflict, unauthorized/forbidden where applicable, external-service failure, and server error.
- Field types, formats, enums, nullable fields, length limits, and examples.
- Ordering guarantees for list responses.
- Authentication or board-access requirements in product terms, without real codes or tokens in examples.

Examples must be generic: `Example Family`, `Member One`, `Member Two`, and `owner@example.com`. Never use real names, addresses, emails, codes, tokens, or personal event details.

## DTO rules

- DTOs are the API boundary. JPA entities are never request or response bodies.
- Request DTOs contain only fields the client may set.
- Response DTOs contain only fields the client needs.
- Server-only fields are excluded: OAuth refresh tokens, seen-message identifiers, internal JSON storage, reminder-sent flags, private keys, password/code hashes, and raw handoff tokens after issuance.
- DTO names should be explicit, such as `CreateBoardRequest`, `BoardResponse`, `BoardItemResponse`, `RoutineResponse`, and `ErrorResponse`.
- Prefer immutable Java record DTOs where practical.
- Validation annotations on DTOs must match OpenAPI constraints.
- Unknown or invalid fields must fail predictably according to the contract; do not silently accept dangerous over-posting fields such as board ownership, token fields, or internal state.

## Resource groups

The contract should organize operations by resource group. Exact paths are defined in `docs/openapi.yaml`, not duplicated here.

Expected groups include:

- Boards/families: create, join, read, rename, members, recovery email, Home Screen handoff.
- Board items: list, create, update, assign, done/undone, delete.
- Routines: list, create, update, tick/untick, delete.
- Member photos: list, upsert, delete.
- Extraction: photo extraction and text/voice-transcript extraction.
- Google sync: connect, callback, sync, sync result, disconnect.
- Push: public key, subscribe, unsubscribe.
- Feedback: submit comments or suggestions.
- Health/status: only if intentionally exposed and safe for public access.

## Status-code conventions

Use contract-defined status codes consistently:

| Situation | Status |
| --- | --- |
| Successful read or update | `200` |
| Successful creation | `201` when the contract defines creation semantics |
| Successful delete or action with no body | `204` only when no response body is returned |
| Validation failure or malformed request | `400` |
| Missing/invalid board access credential | `401` or `403`, as defined by the contract |
| Resource not found | `404` |
| Conflict, duplicate connection, or state conflict | `409` |
| AI or external provider temporarily unavailable | `503` when retryable |
| Unexpected server failure | `500` with a generic error body |

Do not return `200` with an error object for a failed operation unless the contract explicitly defines that legacy behavior and a migration plan exists.

## Error shape

All API errors should use one shape defined in OpenAPI. The shape should include:

- A stable machine-readable code.
- A human-readable message safe to show or log.
- Optional field-level validation details.
- Optional retryable flag for temporary external-service failures.
- Optional correlation/request identifier if implemented.

Error messages must not leak stack traces, SQL, secrets, tokens, family codes, full email content, or personal data.

## Compatibility and versioning

- Additive optional response fields are usually compatible.
- Removing fields, renaming fields, changing types, tightening validation, changing status codes, or changing ordering is potentially breaking.
- Breaking changes require a contract update, frontend update in the same batch, tests, and a deployment/rollback note.
- If old installed PWA clients may call the API after a backend deploy, preserve compatibility or provide a safe upgrade path.
- Do not version by duplicating endpoints casually. Prefer one clear contract and coordinated frontend/backend batches unless a public third-party API is introduced.

## Validation and testing

Before merge:

- Validate `docs/openapi.yaml` with an OpenAPI validator.
- Run backend tests that assert DTO shape, status codes, validation, and error mapping.
- Run frontend type checks/tests against updated client types.
- Check that examples contain only generic data.
- Check that no endpoint returns an entity or server-only field.

Contract tests should cover at least:

- Create/join/read board.
- Create/update/assign/done/delete board item.
- Create/update/tick/delete routine.
- Extraction success, unsure result, and provider-unavailable result.
- Google sync not-configured, connected, duplicate, and disconnect behavior where testable without real accounts.
- Push subscribe/unsubscribe validation.
- Validation and not-found error shapes.

## Swagger/OpenAPI rendering

- A rendered Swagger UI is optional and must be generated from `docs/openapi.yaml`.
- If Swagger UI is exposed from the backend, it must not expose secrets, real examples, admin operations, or environment details.
- Public documentation may link to the contract file. Do not publish a live “try it” surface that encourages using real family codes or tokens in a public page.
- Generated clients or server stubs, if introduced, must be regenerated from the contract and reviewed like code. Generated files must not contain personal examples.

## Change checklist

- [ ] `docs/openapi.yaml` updated first.
- [ ] Specs updated if behavior changed.
- [ ] Backend DTOs/controllers/services match the contract.
- [ ] Frontend types/client match the contract.
- [ ] Tests cover success, validation, not-found/conflict, and external-failure cases.
- [ ] Examples are generic and secret-free.
- [ ] Live endpoint and user flow verified after deployment.



## Always consider all of these together

Every change must consider all of these together: the **Swagger / OpenAPI contract** (`docs/openapi.yaml`), **security** (Spring Security), and the **service code structure** (Controller -> Service -> Repository), plus the frontend client and tests. The agent must correct everything that disagrees — contract, security, backend, frontend, tests, README, and specs — in the same batch.
