# SnapNudge specifications

This directory contains the living product and engineering specifications for SnapNudge. The specs describe the target behavior for the current architecture batch and the rules future changes must preserve.

## Public examples rule

This repository is public. Specs, examples, fixtures, and tests must use generic labels only, such as `Example Family`, `Member One`, `Member Two`, and `owner@example.com`. Never add real names, emails, addresses, invite/family codes, tokens, secrets, or personal calendar/email/shopping/health details.

## Documents

| Document | Purpose |
| --- | --- |
| [`product.md`](product.md) | Product purpose, user flows, behavior rules, and acceptance criteria. |
| [`architecture.md`](architecture.md) | System architecture, traditional Spring layers, integrations, hosting, and security boundaries. |
| [`api-contract.md`](api-contract.md) | Contract-first OpenAPI process for `docs/openapi.yaml`, DTO rules, errors, and compatibility. |
| [`data-model.md`](data-model.md) | Conceptual entities, fields, invariants, lifecycle, and privacy classification. |
| [`development-deployment-verification.md`](development-deployment-verification.md) | Local development, testing, batched deployment, live verification, and rollback. |

The HTTP API contract itself lives at [`../openapi.yaml`](../openapi.yaml). Contributor and agent process rules live at [`../../AGENTS.md`](../../AGENTS.md).

## Source-of-truth precedence

When documents appear to conflict, use this order and then fix the stale document in the same change:

1. **Safety, privacy, and secret-handling rules** in `AGENTS.md` and the architecture/data specs.
2. **`docs/openapi.yaml`** for HTTP paths, methods, DTO fields, status codes, and error shapes.
3. **Product spec** for user-visible behavior and acceptance rules.
4. **Architecture and data-model specs** for layering, persistence, integrations, and invariants.
5. **Existing code and tests** as evidence of current behavior, not as permission to keep behavior that contradicts an approved spec.

If implementation and spec differ, do not silently choose one. Determine whether the change is a bug fix, a spec correction, or an intentional behavior change; update code, contract, specs, and tests together.

## Target architecture summary

- React + TypeScript installable PWA on Vercel.
- Java 25 + Spring Boot 4.2.x backend on Render.
- Traditional Spring layers: Controller -> Service -> Repository -> PostgreSQL.
- DTOs at the API boundary; JPA entities are never returned directly.
- Jackson 3 for JSON.
- PostgreSQL for shared board data.
- Gemini for structured extraction from photos, screenshots, text, and voice transcripts.
- Read-only Gmail and Google Calendar OAuth sync, connected per member.
- Web Push with VAPID and email through Resend for reminders and recovery/feedback mail.
- Contract-first OpenAPI 3.0.3 (Swagger) at `docs/openapi.yaml`.

## How to change a spec

1. Describe the user problem and the desired behavior in the relevant spec.
2. If the HTTP API changes, update `docs/openapi.yaml` before code.
3. Add acceptance criteria that can be tested.
4. Implement backend, frontend, and tests to match.
5. Verify the exact live flow after deployment before announcing the change.

## Assumptions

- The specs describe the target state for the current batch. Some existing code may still be migrating toward these rules.
- Exact endpoint paths and DTO fields are defined only in `docs/openapi.yaml`; these specs intentionally avoid duplicating the full contract.
- Hosting remains on free tiers unless the maintainer explicitly approves a paid service or domain.



## Always consider all of these together

Every change must consider all of these together: the **Swagger / OpenAPI contract** (`docs/openapi.yaml`), **security** (Spring Security), and the **service code structure** (Controller -> Service -> Repository), plus the frontend client and tests. The agent must correct everything that disagrees — contract, security, backend, frontend, tests, README, and specs — in the same batch.
