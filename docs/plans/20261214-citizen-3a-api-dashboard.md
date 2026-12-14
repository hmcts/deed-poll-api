# Plan: the citizen's dashboard, api half (phase 3a)

## Overview

A signed-in citizen will see **their applications and the status of each** on deed-poll-web's new "Your applications"
page (phase 3b, a separate web plan). This plan is the api half: the view model web renders, computed here so that web
decides nothing about status (Steve, 2026-12-01), plus one safety fix to draft deletion that the dashboard's "Delete"
link would otherwise expose.

Every decision below was settled by Steve on 2026-12-14 (the phase 3 parent plan, `plan/citizen-phases-2-4`
`docs/plans/20261202-citizen-3-dashboard.md`, is not on master; its decisions are restated here in full).

**Out of scope:** the web page (phase 3b), timings (phase 4), a "view your application" read, notifications of a status
change, a tombstone for deleted applications.

## Context (read these before changing anything)

- Draft operations: `src/main/java/uk/gov/hmcts/reform/deedpoll/api/citizen/controller/CitizenApplicationController.java`
  (`list()` is `GET /citizen/applications`, `delete()` is `DELETE /citizen/applications/{id}`).
- Draft list DTO: `api/citizen/dto/ApplicationSummaryResponse.java` (`id`, `updated_at`, `expires_at`).
- Draft service: `domain/citizen/CitizenDraftService.java` (`list`, `delete`).
- Draft SQL: `repository/CitizenApplicationRepository.java`: `list`, `delete`, and `HOLDS_MONEY` with the long comment
  on `deleteExpired` explaining why the money check is re-asked after the row lock. **Read that comment.**
- Submission link: `repository/CitizenSubmissionRepository.java` and `src/main/resources/db/migration/V62__citizen_submission.sql`
  (`deedpoll_citizen_submission`: `draft_id`, `owner_uid`, `deed_poll_id`, `reference`, `submitted_at`; `ON DELETE CASCADE`
  from the case).
- Payments: `domain/citizen/CitizenPaymentService.java` (`status`, `fetch`), `domain/citizen/ExpiredDraftPayments.java` (how a
  stored status is refreshed from GOV.UK Pay, and `answeredBy`), `repository/CitizenPaymentRepository.java` (`latest`,
  `recordStatus`, `abandonStaleClaims`), `docs/CITIZEN-PAYMENT.md`.
- Case state: `entity/DeedPoll.java` (`state`, `type`, `newForename`, `newMiddleName`, `newSurname`,
  `awaitingConfirmationSince`), `entity/enums/DeedPollState.java`, `domain/deedpoll/CaseState.java` (the date cascade),
  `domain/deedpoll/DeedPollValidation.isMinor`.
- The deletion fence: `entity/DeletionFenceSql.java` (`LIVE_CASES`, `UNFENCED_CASE`). A native read of cases **must** use it.
- Answers: `domain/citizen/CitizenApplicationMapper.java` and `docs/CITIZEN-ANSWER-MAPPING.md` (`journeytype_radios_1`,
  `ajnewname_text_1..3`).
- Security and spec: `config/OpenAPICitizenSecurity.java`, `config/NamespaceSeparationSecurityTest.java` (test),
  `config/CitizenRateLimitFilter.java`.
- Tests to copy the style of: `src/test/java/uk/gov/hmcts/reform/deedpoll/api/citizen/controller/CitizenApplicationControllerTest.java`,
  `CitizenSubmitTestBase.java`, `CitizenPaymentControllerTest.java`, `domain/citizen/CitizenDraftExpiryPaymentsTest.java`.
- Repo rules: `CLAUDE.md` (the `/citizen/**` and GOV.UK Pay sections, and "A deletion request (V48) is a fence").

## Decisions (implement these, do not revisit)

1. **One operation, backward compatible.** `GET /citizen/applications` stays the list, newest first.
   - **Without a parameter it answers exactly the drafts it answers today** (unsubmitted, unexpired, owner-scoped), with the
     new fields below added. deed-poll-web's current sign-in resume reads this list and opens the newest entry, so a
     submitted entry in the default answer would break the deployed web until phase 3b ships. Existing fields keep their
     names, types and meaning.
   - **`?include=submitted`** adds the caller's submitted applications. Any other value of `include` is a 400.
   - Each item carries:
     - `id` (the draft id for both kinds; a submitted application is addressed by its draft id, as submit already is),
       `kind` (`adult`, `minor` or null), `title` (the new name, or null), `status`, `action`;
     - `started_at` (the draft's `created_at`; null for a submitted application whose draft has expired),
       `updated_at` (drafts only; null when submitted), `expires_at` (drafts only; null when submitted),
       `submitted_at` and `reference` (submitted only);
     - `deletable` and `paid` (decision 5; both false when submitted).
   - Order: newest first by `coalesce(updated_at, submitted_at)`, then `id`.
2. **Citizen statuses are their own enum** (`CitizenApplicationStatus`), mapped in one place (`CitizenStatuses.of`), never the
   caseworker state on the wire. Checked first to last:

   | Wire value | Shown by web as | From |
   |---|---|---|
   | `IN_PROGRESS` | In progress | an unsubmitted draft |
   | `CONFIRMATION_NEEDED` | We need you to confirm | the case's `awaitingConfirmationSince` is set |
   | `MORE_INFORMATION_NEEDED` | We need more information | stored `state` is `AwaitingFurtherDocs` |
   | `RECEIVED` | Received | `Received` or `ReadyForMaster` |
   | `BEING_CONSIDERED` | Being considered | `ReferredToMaster` |
   | `SIGNATURE_NEEDED` | Sign and return your deed poll | `AwaitingSignature` |
   | `BEING_ENROLLED` | Being enrolled | `AwaitingEnrolment` |
   | `ENROLLED` | Enrolled | `Enroled` |
   | `RETURNED` | Returned | `Returned` without a confirmation wait |

   - No date comparison: a further-documents request after Ready for Master reads `RECEIVED` (Steve). `ReferredToMaster` still
     reads `BEING_CONSIDERED` after the Master's decision until a signature is requested (accepted).
   - The mapping is an exhaustive `switch` over `DeedPollState` with no `default`, so a new state fails to compile; a test
     also walks `DeedPollState.values()`.
   - The stored `state` column is used (it is derived on every write by `CaseState`), not a re-derivation.
3. **Where submitted applications come from.** V62's `deedpoll_citizen_submission` rows for the caller's `owner_uid`,
   joined to the **live, unfenced** case through `DeletionFenceSql` (`LIVE_CASES` or `UNFENCED_CASE`). Never from the draft
   row, which expires after submission. Consequences, all intended (Steve):
   - A deleted application disappears (its submission row cascades away). No "Removed" status, no tombstone.
   - While a deletion request is pending the case is fenced and the application is absent; it reappears if restored.
   - `started_at` comes from a left join to the draft and is null once the draft has expired.
   - `title` and `kind` of a submitted application come from the case (`newForename`, `newMiddleName`, `newSurname`
     joined with single spaces, blanks skipped; `kind` from `DeedPollValidation.isMinor`). For a draft, from its answers:
     `ajnewname_text_1..3` the same way, and `journeytype_radios_1` (`Adult` → `adult`, `Minor` → `minor`, anything
     else or absent → null). Title null when no name part is present.
4. **Nothing internal reaches the citizen.** The response is a citizen-namespace DTO built by an explicit mapper. No case
   `id`, CCD reference, notes, referral details, Master or caseworker names, documents, Gazette state, fee reference,
   payment ids or references, dates other than those in decision 1, and no count or figure about the court as a whole.
   - `NamespaceSeparationSecurityTest` keeps the namespaces apart (extend it if the new DTO needs naming there).
   - A test builds the view from a case with **every** internal field set (notes, a referral, a fee reference, a CCD
     reference, Gazette fields) and asserts that none of their values, and no unexpected property, appears in the JSON.
5. **A draft that holds money is never deleted** (Steve, 2026-12-14). On master today `DELETE` ignores `HOLDS_MONEY`
   although draft expiry honours it, so a citizen can delete a draft they have paid for, leaving payment rows with no draft.
   - `CitizenDraftService.delete` runs **outside any transaction** (it now calls GOV.UK Pay; refuse an active transaction as
     `CitizenPaymentService.status` does). Order:
     1. Owner-scoped existence check (404 as today for another citizen's, an expired, a submitted or an unknown draft).
     2. `payments.abandonStaleClaims(CitizenPaymentService.STALE_CLAIM_SECONDS)`.
     3. If the draft's latest payment has a GOV.UK Pay id and its stored status is not one of the ended-unpaid statuses
        (`not_created`, `failed`, `cancelled`, `error`), ask GOV.UK Pay once for it (the client's own single read retry
        applies; add none), and record the status only when `answeredBy` matches, exactly as `ExpiredDraftPayments` does.
        A read that fails, or no key configured, leaves the stored status, so the next step refuses: never a delete on a
        failed read.
     4. In one short transaction: lock the draft `FOR UPDATE` (owner-scoped), then `DELETE … AND NOT HOLDS_MONEY`
        (re-asked after the lock, for the reason the `deleteExpired` comment gives: a payment claim locks the draft
        `FOR SHARE`). Audit `CITIZEN_DRAFT_DELETED` only when a row was deleted, in that transaction.
     5. If the draft still exists and holds money: **409** with `DraftError` and a new `CitizenDraftRefusal.HOLDS_PAYMENT`,
        words: "This application has a payment and cannot be deleted". Nothing changes and nothing is audited.
   - `deletable` on each draft: true when the draft does not hold money on its **stored** statuses (the same
     `HOLDS_MONEY` expression in the list query; no GOV.UK Pay call from the list).
   - `paid`: the draft's latest payment's stored status is `success`. Stored status only, a display hint, never evidence.
   - Logs: no uid, no payment id beyond `GovUkPayment.lastFour`, no reference. Copy `ExpiredDraftPayments`' log lines' shape.
6. **`action`**: `CONTINUE` for every unsubmitted draft (including one whose payment is started or taken: payment start is
   idempotent per draft, so the journey itself resumes payment), `NONE` for a submitted application. No `VIEW` and no `PAY`.
7. **Published.** The OpenAPI operation states the `include` parameter, the new properties (with `nullable` where null is
   possible), the status enum, the 400 for a bad `include`, and on `DELETE` the 409 `HOLDS_PAYMENT` with the `DraftError`
   schema and 503 is **not** used (a failed GOV.UK Pay read is the 409). Rate limits are unchanged: the list stays in the
   `citizen-draft-read` bucket and the delete in `citizen-draft-write`.
8. **Performance bounds.** Drafts are already capped at `MAX_DRAFTS` (10). Submitted applications: at most 100 per answer,
   newest first (state that cap in the spec). One query per kind, no per-item query.

## Constraints

- **Run Gradle in the foreground** with a 600000 ms timeout, never in the background. Before starting one, check
  `pgrep -f 'gradlew|GradleWorkerMain'` and wait if another build is running. If a build outlives the cap, stop and record it.
- Never edit a committed Flyway migration. This plan needs **no migration**; if one seems needed, stop and record why.
- No live calls to GOV.UK Pay or IDAM in tests: WireMock only, as the existing citizen tests do.
- Do not change `deleteExpired`, `HOLDS_MONEY`'s meaning, the submit, or the payment start.
- A container or Testcontainers timeout is an environment failure: re-run once, then record it rather than changing tests.

## Development Approach

- One task at a time, in order. Commit after each.
- Tests beside the code; Postgres-backed for the repository queries and the delete race, as the existing citizen tests are.

## Validation Commands

Run from this repository root, in the foreground, one at a time. They must be green after every task.

```bash
JAVA_TOOL_OPTIONS=-XX:UseSVE=0 TESTCONTAINERS_RYUK_DISABLED=true flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

`checkstyle.sh` must print `checkstyle: OK`.

## Implementation Steps

### Task 1: The status mapping
- [ ] `domain/citizen/CitizenApplicationStatus` (decision 2's wire values) and `CitizenStatuses.of(DeedPoll)` (or of the few
  fields it needs), exhaustive over `DeedPollState`, confirmation wait first.
- [ ] Tests: one per `DeedPollState`, the confirmation wait beating `Returned`, `AwaitingFurtherDocs`, `ReadyForMaster` with
  `awaitingFurtherDocsInfo` set reading `RECEIVED`, and a walk over `DeedPollState.values()`.

### Task 2: The view model and the list
- [ ] Repository: the drafts query gains `created_at`, the title/kind source answers, `deletable` (`NOT HOLDS_MONEY`) and
  `paid`; a new owner-scoped submitted-applications query over `deedpoll_citizen_submission` joined to the live unfenced case
  (decision 3), capped at 100.
- [ ] Service and DTO: extend `ApplicationSummaryResponse` additively (decision 1), the explicit mapper (decision 4), title and
  kind rules (decision 3), `action` (decision 6), `include` parsing (400 otherwise).
- [ ] Tests (Postgres): default list unchanged for an existing client (same three fields, same values, same order, no
  submitted entries); `include=submitted` lists a submitted application with its reference and status; another citizen's
  drafts and submissions absent; an expired draft absent; a fenced case absent and present again after the request is
  removed; a deleted case absent; ordering; title and kind for drafts with and without a name, and for a minor case; the
  every-internal-field test; `deletable`/`paid` from stored statuses.

### Task 3: Delete never loses a payment
- [ ] `CitizenDraftService.delete` per decision 5, the repository's locked delete, `CitizenDraftRefusal.HOLDS_PAYMENT`, the 409
  through the existing conflict handler.
- [ ] Tests: a draft with no payment deletes (204, audited); a draft whose payment ended unpaid deletes; a stored `created`
  payment that GOV.UK Pay now reports `failed` deletes and records `failed`; one GOV.UK Pay reports `success` is 409 and
  records `success`; GOV.UK Pay unavailable is 409 and nothing changes; no key configured with an unfinished payment is
  409; a mismatched answer (another id or reference) is not recorded and is 409; a draft whose claim is in flight is 409;
  nothing is audited on a 409; delete inside a transaction throws.
- [ ] Postgres race test: a payment claim committed between the refresh and the delete makes the delete refuse.

### Task 4: Spec and docs
- [ ] OpenAPI per decision 7; the citizen spec test (or the one that lists the published citizen paths) updated.
- [ ] `CLAUDE.md` (`/citizen/**` section: the list's `include`, the status enum, the delete rule), `docs/CITIZEN-PAYMENT.md`
  ("Money taken never loses its draft" now covers the citizen's own delete), and a short `docs/CITIZEN-DASHBOARD.md`: the
  wire contract, the status table, what web (phase 3b) must do, and the deploy order (this api first; web's resume keeps
  working because the default list is unchanged).

## Success criteria

- An existing web client sees the same default list as before; `?include=submitted` gives the dashboard everything it needs
  in one call.
- No delete can remove a draft that may hold money, including across the race with a payment claim.
- Every validation command green.
