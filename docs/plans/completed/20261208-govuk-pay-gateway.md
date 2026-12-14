# Plan: take the citizen's payment through GOV.UK Pay directly (phase 2e)

## Overview

Plan 20261207 (api#301) made a citizen's submit depend on a `PaymentGate` and shipped only a fail-closed default and a
test stand-in. Steve has now decided (2026-12-08) that deed-poll integrates with **GOV.UK Pay directly** and does **not**
onboard to CFT Fees & Pay (`ccpay-payment-app`). This plan builds the real thing behind that seam:

1. `POST /citizen/applications/{id}/payment` starts a GOV.UK Pay payment for the draft and answers where the citizen pays.
2. `GET /citizen/applications/{id}/payment` answers the payment's state, for web's return page.
3. `GovUkPayPaymentGate` verifies, at submit time, by asking GOV.UK Pay itself (polling; no webhook).
4. The fee is a **Delivery Manager process setting** (Steve, 2026-12-08), in pence, unset until one sets it.

The api holds the GOV.UK Pay API key; web holds none. GOV.UK Pay accounts and per-environment keys are created and put in
Key Vault by **Steve** (infra follow-up for the vault alias); until a key is mounted the gate stays fail-closed.

**This supersedes `docs/plans/fees-and-pay-1-ways-to-pay-card.md`** (Payment App, Service Requests, S2S to payment-app, the
ccpay callback): add a note saying so at the top of that file; do not delete it.

**Stacked on api#301** (branch `plan/citizen-submit-confirmation`): it needs `PaymentGate`, `VerifiedPayment`,
`CitizenSubmitService` and the V62/V63 tables. Review with `-b origin/plan/citizen-submit-confirmation`. When #301 merges
the PR for this plan must be retargeted to `master` before it is merged.

**Out of scope:** web changes (start payment, return page, reorder the journey), admin's settings screen for the fee,
refunds and cancellation of an abandoned payment, reconciliation reporting, the live-account go-live checklist, and the fee
amount itself (nothing here invents a number).

## Context

- The seam: `domain/citizen/PaymentGate` (contract in its javadoc: successful status, exact fee, GBP, bound to this citizen
  and draft; throws `PaymentRefusedException` or `PaymentGateUnavailableException`), `VerifiedPayment`, `NotOnboardedPaymentGate`
  (default), `StandInPaymentGate` (only while `deedpoll.citizen.payment.stand-in=true`; chart AAT/preview only, pinned by a test),
  `CitizenSubmitService` (check order: draft, replay, creation switch, email and completeness, gate, one transaction).
  `VerifiedPayment.reference` is unique on the case (V62) and is what ties one payment to one case.
- Process settings precedent: `draftRetentionDays` (V58): column on the V40 singleton, `ProcessSettingsService.draftRetention()`
  read at each use with no cache, optional on the PUT, history in `deedpoll_process_settings_change`, `MANAGE_PROCESS_CONFIG`
  (Delivery Manager only), `CaseworkerProcessSettingsController`, `ProcessSettingsResponse`. Mirror it exactly.
- HTTP client precedent for a remote service: `auth/IdamHttp`, `auth/RoleAssignmentClient`, `storage/CdamPermanentDelete`
  (timeouts, `NoConnectionRetry`, never log bodies or secrets). Secrets: the chart's `keyVaults` list in `values.yaml` and its
  `alias`; a Flux override replaces the list, so any new secret has to be added where the others are restated (see the chart's comments).
- Drafts: `CitizenApplicationRepository` (`deleteExpired`, owner-scoped reads), `CitizenDraftExpiry`. Citizen is the userinfo
  `uid`, never logged (`logId()`, `digest()`).
- GOV.UK Pay's public API (read its current documentation when you write the client; do not guess a field): base URL
  `https://publicapi.payments.service.gov.uk`, `Authorization: Bearer <api key>`, `POST /v1/payments` with `amount` (pence),
  `reference`, `description`, `return_url` (and optionally `email`), answering `payment_id`, `state.status`/`finished` and
  `_links.next_url.href`; `GET /v1/payments/{id}`. The same URL serves sandbox and live: **the key chooses the account**, so the
  environment's key (sandbox in AAT/preview/demo/ithc, live in prod) is the only difference. A payment link is valid for a limited
  time; success is `state.status = success`.
- Next free migration: the highest is V63 at the time of writing. Take the next free number when you write it; never edit a
  deployed V-file; never reserve a number.
- Read `CLAUDE.md`, especially the citizen, process-settings and "Rules that break things silently" sections.

## Decisions (implement these, do not revisit)

1. **GOV.UK Pay direct, polled.** No webhook, no Payment App. The gate asks GOV.UK Pay at submit time; the stored status is a
   convenience, never evidence.
2. **The fee is a Delivery Manager setting, `feeAmountPence`** (V-next column on the V40 singleton; integer pence, 1 to 100,000;
   **NULL until set**; optional on the PUT; a revision-checked write with a history row, as `draftRetentionDays`). While it is
   NULL, start-payment is refused `503` with a citizen-safe body and nothing is created at GOV.UK Pay. Publish it in the
   process-settings response and OpenAPI. Admin's screen is a separate admin plan.
3. **The fee is frozen onto each payment** when it is started (`amount_pence` on the payment row) and the gate checks GOV.UK
   Pay's amount against **that**, not the current setting, so a Delivery Manager's change never fails an in-flight payment and
   never lets a citizen underpay.
4. **A payment is bound to a citizen and a draft.** New table `deedpoll_citizen_payment` (id, `owner_uid`, `draft_id`,
   `govuk_payment_id` unique, `amount_pence`, `status` last seen, `created_at`, `updated_at`). The reference sent to GOV.UK Pay
   is a random, non-identifying value the api generates and stores; it carries no name, email, draft content or `uid`. The
   description is a fixed string. The `return_url` is built by the api from configuration (`CITIZEN_PAYMENT_RETURN_URL`), never
   from a request value, so there is no open redirect.
5. **Start is idempotent per draft.** If the draft already has a payment that GOV.UK Pay reports as not finished, start answers
   that payment's `next_url` (fetched from GOV.UK Pay) and creates nothing; a finished-and-failed, cancelled or expired one is
   replaced by a new one; a **successful** one is answered as already paid (`200`, `state: success`, no `next_url`). One open
   payment per draft.
6. **Create is never retried automatically** (a retry could take two payments). If GOV.UK Pay answers but the row cannot be
   written, the orphan is an unpaid, unreferenced payment that expires; log a WARN (fixed prose, last four of the id).
7. **The real gate** `GovUkPayPaymentGate` finds the payment row for this citizen and draft, fetches the payment from GOV.UK
   Pay, and returns a `VerifiedPayment` only when: status is `success`, the amount equals the frozen `amount_pence`, the
   payment's reference equals the stored one, and the id is the one stored (so it cannot be another draft's payment). Currency
   is GBP (GOV.UK Pay only takes GBP; set it from the account, assert nothing the response does not carry). Any other status is
   `PaymentRefusedException` (a not-finished payment is "still in progress", not a failure); unreachable, a 5xx, a timeout or an
   unreadable body is `PaymentGateUnavailableException`. Never retry inside the gate beyond one bounded read retry.
8. **Which gate is live** is decided by configuration, fail-closed: stand-in only when its property is true (unchanged); else
   the real gate when `GOVUK_PAY_API_KEY` is present; else `NotOnboardedPaymentGate`. A test pins that the stand-in cannot be on
   where the chart marks prod, and that a missing key never selects the real gate.
9. **Money taken must never lose its draft.** A draft whose payment is `success`, or not known to have ended unpaid, is **not**
   deleted by `CitizenDraftExpiry`/`deleteExpired` (extend the submitted-draft exclusion from #301), and the payment row is kept
   if the draft is deleted by the citizen or by application deletion (no cascade; the row holds no answer content). A paid draft
   that never submits is surfaced by one WARN count per expiry run (not an alert design) and a documented operator query in
   `docs/CITIZEN-PAYMENT.md`.
10. **Logging, audit, secrets.** The key, `next_url`, GOV.UK Pay response bodies, the `uid` and email are never logged, audited
    or put in an error; a payment id only as its last four characters. Audit `CITIZEN_PAYMENT_STARTED` (field names and the
    amount in pence only) under `AuditActor.citizen(uid)`. Both new operations sit on the citizen chain with its S2S + bearer,
    the citizen rate-limit buckets, and published `ServiceAuthorization` + `CitizenAuthorization`.
11. **Errors.** `401/403` as the other citizen routes; `404` for another citizen's, expired or unknown draft; `503` when no fee is
    set, no key is configured, or GOV.UK Pay is unreachable at start; `409` is not used. State each response in the OpenAPI.
    *As built (decisions 7 and 11):* a GOV.UK Pay `404` is also treated as unavailable (`503`, "the key changed"), never as
    unpaid; and start is also `503` when no return URL is configured, another start's create is in flight, or GOV.UK Pay's
    payment comes back finished or without a `next_url`. See `docs/CITIZEN-PAYMENT.md`, "Responses".
12. **Tests never call GOV.UK Pay.** WireMock only, with fixtures shaped from the documentation. Cover each state, an amount
    mismatch, a reference mismatch, another draft's payment id, an unreadable body, a timeout, and no key.

## Development Approach

- One task at a time, in order. Commit after each. Foreground builds, one command at a time, `flock /tmp/sonar-full-suite.lock`
  around Gradle. Postgres-backed tests where the repository does so.

## Validation Commands

Run from this repository root, in the foreground, one at a time. They must be green after every task.

```bash
flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

`checkstyle.sh` must print `checkstyle: OK`.

## Implementation Steps

### Task 1: The fee setting
- [x] Migration, `ProcessSettings`/service/repository/DTO/controller, history row, OpenAPI, `ProcessSettingsService.feeAmountPence()`
  (empty when unset), validation 1 to 100,000, optional on the PUT, tests mirroring `draftRetentionDays`.

### Task 2: The GOV.UK Pay client
- [x] A small client in its own package (create, get), configuration (`GOVUK_PAY_URL`, `GOVUK_PAY_API_KEY`, timeouts), the chart's
  `keyVaults` alias and values (key from the vault, URL and return URL per environment, nothing set for prod's key by this PR),
  fixtures and WireMock tests (decision 12). No secret in a default, a log or a `toString`.

### Task 3: Start and status
- [x] Migration for `deedpoll_citizen_payment`; repository; `CitizenPaymentService`; the two operations (decisions 2 to 6, 10, 11);
  audit; rate limits; OpenAPI with every response stated; tests for idempotent start, replacement, already-paid, fee unset, no key,
  unreachable, another citizen's draft.

### Task 4: The real gate and selection
- [x] `GovUkPayPaymentGate` (decision 7), selection (decision 8), the draft-expiry protection (decision 9), tests for every
  refusal and unavailable case, and the end-to-end submit through the real gate against WireMock: paid draft becomes one case and
  one queued confirmation; an unpaid, mismatched or other-draft payment writes nothing.

### Task 5: Docs
- [x] `docs/CITIZEN-PAYMENT.md` (the flow, the setting, key and sandbox/live handling, the operator query, what web and admin must
  do), `CLAUDE.md`, `README.md`, `docs/DEPLOYMENT.md`, `docs/CITIZEN-SUBMIT.md` (the stand-in is now for tests and local only), the
  note at the top of `fees-and-pay-1-ways-to-pay-card.md`. List in the PR what Steve must supply (accounts, per-environment keys in
  Key Vault, the fee via the Delivery Manager setting) and what web and admin must build.

## Success criteria

- With a sandbox key and a fee set, a citizen can start a payment for a draft, pay at GOV.UK Pay, and submit; only a payment that
  GOV.UK Pay reports successful, for the frozen amount, belonging to that citizen's draft, creates the case.
- With no key or no fee, every start and submit refuses safely and writes nothing.
- A paid draft is never deleted by expiry. Every validation command is green.
