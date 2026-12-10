# Plan: a citizen's paid application becomes a case, and they are emailed a confirmation (phase 2d)

## Overview

Today the api offers a citizen only drafts (`/citizen/applications`, phase 2a). Nothing turns a draft into a case, and no
applicant email is sent. This adds the last step of the journey, in the order Steve set (2026-12-07):

**complete the application → make a payment → submit → application confirmed and in the admin queue.**

`POST /citizen/applications/{id}/submit` runs **only after a verified payment**, then in **one transaction** creates the case
(the same `DeedPollService.createDeedPoll` caseworkers use, so it gets a reference), records the payment evidence, marks the
draft submitted, and queues one confirmation email to the **correspondence email** the citizen gave. The email is sent only
after that transaction commits, so a rolled-back submit sends nothing and a Notify failure can neither lose nor repeat an
application.

GOV.UK Pay is not onboarded yet. Payment is therefore a **seam** (`PaymentGate`) that the submit calls before persisting:
the real implementation arrives with onboarding, and until then only a clearly non-production stand-in exists. The seam is a
hard gate, never a default.

**This supersedes `unpaid-online-applications.md`'s agreed lifecycle for the online route**: a case is never created
unpaid, so there is no withheld-from-queue state, day-three reminder or seven-day expiry for it. Add a note saying so at
the top of that file (do not delete it; its Task 2 recovery-grant design is untouched and may be dropped later by Steve).

**Out of scope:** the web changes (the journey must pay *before* it submits; today web submits, then asks for the fee, then
pays, against the mock), GOV.UK Pay onboarding and the fee itself, the dashboard (phase 3), timings (phase 4), and draft
documents.

## Context

- Drafts: `api/citizen/controller/CitizenApplicationController.java` (five operations), `domain/citizen/CitizenDraftService.java`
  (owner-scoped; other, expired and unknown ids are one 404; `STALE_REVISION`/`TOO_MANY_DRAFTS` are the 409 codes via
  `CitizenDraftConflictError`/`DraftError`), `CitizenDraftSchemas`, `CitizenApplicationRepository`, table
  `deedpoll_citizen_application` (V57, V58). The citizen is the IDAM userinfo `uid`; never log it.
- Case creation: `domain/deedpoll/DeedPollService.createDeedPoll(DeedPollPatch, WriteContext)` (`@Transactional`; honours
  `deedpoll.cases.creation-enabled` / `CASE_CREATION_ENABLED`, which the chart turns **off in prod** until the api's own
  serial range is deployed; off refuses creation *before* a reference is allocated). `ReferenceNumberService.allocateForCreate`.
  The caseworker route is `CaseworkerCaseController` (create, then `CcdLinkOnCreate`).
- CCD link: `ccd/CcdLinkOnCreate` — best effort, **after commit and never inside a transaction** (a caller in a transaction is
  refused). Whatever is not linked is taken by `CcdLinkingTimer`.
- The outbox: `notify/NotificationOutbox` (`drain`), `NotificationDeliveryTransactions`, `NotificationSender`,
  `NotifyEmailSender`, `NotifyProperties` (template ids per environment, `DEED_POLL_PLACEHOLDER` when unprovisioned),
  `CaseEmailService` (a caseworker send resolves, enqueues in a local transaction, and the drain runs after commit).
  Gazette and Master emails (`domain/masters/MasterEmail*`, `notify/GazetteNotify`, `MasterEmailSender`) are the precedent for
  a system-sent email that is not a caseworker template.
- **Do not add the confirmation to `notify/EmailTemplate`.** `EmailTemplate.values()` drives the published caseworker
  email-type list (`config/OpenAPIEmailTemplates.java`), `DocumentDeletionService`, and what a caseworker may offer; a
  system-sent email must not appear in the Email tab or the spec. Add a separate notification kind beside the Master one, and
  check what `NotificationOutbox` rows need (kind, recipient, personalisation, idempotency key) before choosing.
- The web journey's answer field names (what a draft's `answers` holds) are in deed-poll-web
  `libs/deed-poll-journey/src/journey/pages/*.ts` (40 files), read with
  `git -C /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/deed-poll-web show origin/master:<path>`
  (the web clone is at the workspace root, not beside this worktree). The correspondence
  email field is `submittersemailaddress_email_1`.
- Migrations: the highest is V60 at the time of writing. Take the **next free number when you write it**; never edit a V-file
  once it has deployed (a preview migrates AAT's database) and never reserve a number.
- Read `CLAUDE.md` first, in particular its staff-permission, citizen, outbox and "Conventions worth knowing" sections.

## Decisions (implement these, do not revisit)

1. **The order is pay, then submit.** A case is created only after a verified payment. There is no unpaid case, so none of
   `unpaid-online-applications.md`'s lifecycle applies to this route.
2. **Payment is a seam: `PaymentGate`.** `VerifiedPayment verify(String citizenUid, UUID draftId)` (or the nearest shape the
   existing code suggests) answers the payment reference, the amount in pence, and when it was taken, or refuses. It is the
   **only** thing that decides whether a submit may proceed; a request body, header or query value is never evidence of payment.
   Two implementations: a real one is **not** built here (GOV.UK Pay is not onboarded; leave a documented, failing-closed
   `NotOnboardedPaymentGate` as the default so a deployed environment refuses every submit with a clear 503 until it is);
   and a stand-in selected only by an explicit property `deedpoll.citizen.payment.stand-in=true` (`CITIZEN_PAYMENT_STAND_IN`),
   which the **chart sets only in AAT and preview, never prod** and which a test fails the build on if any other values file
   sets it (as `PERSONA_SWITCHER_ENABLED` is pinned in admin). The stand-in accepts a payment reference the test or tester
   supplies and returns a fixed fee; it is labelled in logs and in the case's payment evidence as a stand-in.
3. **One payment, one case.** The payment reference is unique on the case it creates (a unique index), and the draft links to
   the case it became. A second submit of the same draft returns the **same** reference with `200` and creates nothing; a
   second draft presenting an already-used payment reference is a 409 `PAYMENT_ALREADY_USED`. A submit that fails after a
   payment (any 5xx, a lost answer) is retried by the same call with the same draft and finds the case if it was created.
4. **Submit is one transaction** (case row via `createDeedPoll`, payment evidence, draft marked submitted with the case id, one
   outbox row for the confirmation). The CCD link (`CcdLinkOnCreate`) and the outbox drain run **after** it commits, outside any
   transaction, and never change the submit's answer. A failure of either leaves the case persisted and the email owed.
5. **The confirmation email goes to the correspondence email in the draft's answers**, not the sign-in account's address and
   not anything the request carries. A draft with no valid correspondence email is refused `400` naming the field **before**
   a payment is verified or anything is written, so no case is created that cannot be confirmed. (Steve, 2026-12-07.) The
   address is never logged and never appears in an error.
6. **The email is sent only after the application is persisted.** It is queued in the submit's transaction and sent from the
   outbox after commit, with the outbox's own retry. Idempotency key: derived from the case id, so a retried submit or a
   replayed drain sends at most one. No email for a rolled-back submit, a refused submit, or a draft that was merely saved.
7. **Wording is a placeholder for the business to replace.** Notify template id from configuration
   (`NOTIFY_TEMPLATE_CITIZEN_CONFIRMATION`, `DEED_POLL_PLACEHOLDER` by default, so an unprovisioned environment refuses to send
   it exactly as the others do), personalisation `reference` (the case's reference) and `applicant_name` (the new name, or
   omit if the answers hold none). Put the suggested Notify body in the PR for Steve to supply as the template:
   "Your application to change your name by deed poll has been received. Your reference number is ((reference)). Keep it in
   case you need to contact us. We will check your application and contact you at this address if we need anything else."
8. **The answers→case mapping is built here and reviewed by Steve in the PR.** A table in `docs/CITIZEN-ANSWER-MAPPING.md`
   lists every journey answer field, the case column it fills, its conversion, and any field deliberately not stored. A test
   pins the table to the journey's field list (a resource file `src/test/resources/…/citizen-journey-fields.json` taken from the
   web pages, noting its source commit) so a field added to the journey fails the api build until it is mapped or declared
   unstored. A draft that does not map to a valid case is refused `400` with the offending field names (never values).
9. **The case is admitted straight into the normal queue.** Verified payment has already happened, so the case is an
   ordinary new case with its payment evidence recorded, the origin recorded as online (a server-set value an ordinary patch
   cannot change), and the same defaults a caseworker-created case gets. Nothing about the case is withheld from any list.
10. **Prod stays off.** The submit honours `CASE_CREATION_ENABLED` exactly as the caseworker create does: off refuses with a
    citizen-safe 503 before anything is allocated or verified. It is never enabled by this plan; re-enabling prod is Steve's call
    once the serial range is deployed and `PaymentGate` has a real implementation.
11. **Errors and logging.** `401`/`403` as the other citizen operations; `404` for another citizen's, expired or unknown draft
    (the same 404 as everywhere); `400` field errors name fields only; `409` code `PAYMENT_ALREADY_USED` (a second submit of an
    already-submitted draft is not an error: see decision 3); `503` when creation is off or no payment gate is configured. Never log an answer, a
    `uid`, an email address, a name or a payment reference beyond its last four characters.

12. **Payment evidence and the stand-in's input (review, Pip).** `PaymentGate.verify(citizenUid, draftId)` is the contract; a
    request never carries evidence. A real gate must confirm: payment status successful, amount equals the fee the api expects,
    currency GBP, and the payment is bound to this citizen and this draft. State that contract in `PaymentGate`'s javadoc and
    `docs/CITIZEN-SUBMIT.md`; test refusals for each mismatch against the stand-in's recorded payments. The stand-in has no
    free-text reference: it reads a recorded stand-in payment (a table or in-memory store, created only through a
    non-production setup path, e.g. a test helper, or a stand-in-only endpoint that exists solely while the stand-in property is
    true and is bound to the caller's citizen and a draft id) so a tester cannot invent evidence for someone else's draft.
13. **A complete application is checked before payment (review, Pip).** `createDeedPoll` permits incomplete cases, so mapping
    to a `DeedPollPatch` is not enough. Before the gate is called, run the existing submission-validation rules
    (`DeedPollValidation`/`FormValidation`: find the path caseworkers' submit-for-completeness uses and reuse it, do not
    restate the rules) on the mapped patch, and refuse `400` with field names only. Tests: each missing required field.
    The web follow-up must apply the same check before it sends the citizen to pay.
14. **Order of checks (review, Pip).** Owner-scoped draft load, then already-submitted replay (return the existing reference
    without re-verifying payment), then creation switch (a citizen-submit preflight that reads the same property; 503
    citizen-safe, mapping `DeedPollService`'s `ConflictError(CREATION_DISABLED)` too, so the existing guard stays for
    caseworkers), then correspondence email and completeness (400), then `PaymentGate`, then the transaction. Tests: with
    creation off the gate is never called and no reference or case is allocated.
15. **System notification dispatch and visibility (review, Pip, verified).** `NotifyEmailSender.prepare` resolves only
    `EmailTemplate` members and permanently refuses an unknown template name, and `CaseEmailService.correspondence` lists every
    `deedpoll_notification` row for a case. So a confirmation row in that table would fail at send and show in the Email tab.
    Task 4 must choose and specify one of: (a) a separate ledger beside `deedpoll_master_email` (own table, own sender, own
    drain, the Master precedent, recommended: nothing in the case history to filter), or (b) the case outbox with a dispatch
    branch in the sender and a history/selectable-type/spec filter. Whichever is chosen, tests prove actual dispatch (right
    Notify template id and personalisation), failure behaviour (unprovisioned is a visible skip, not a retry loop; the
    case note rule in CLAUDE.md is decided explicitly), and exclusion from caseworker history, the selectable email types and
    the published template list.
16. **Replay, concurrency and retention (review, Pip, verified).** Submit locks the draft row `FOR UPDATE`
    (`CitizenApplicationRepository` has the locking read) and rechecks the submitted state under the lock, so two simultaneous
    submits of one draft create one case. Two drafts using one payment: the unique payment-reference index decides, the loser
    gets 409 `PAYMENT_ALREADY_USED` and rolls back whole. A submitted draft must **not** be deleted by expiry, because
    `deleteExpired` and the `expires_at > now()` reads would lose the draft-to-case link: either exclude submitted drafts from
    `deleteExpired` and the expiry filter on the replay read, or keep a minimal owner-scoped submission record
    (owner, draft id, case id, reference) for a stated retention (default: the case's life, cleared by application deletion as
    drafts' `deed_poll_id` is). Choose one, state it in `docs/CITIZEN-SUBMIT.md`, and test replay across the expiry/cleanup
    boundary. Postgres concurrency tests for both races.

## Development Approach

- One task at a time, in order. Commit after each.
- Run the build in the **foreground**, one command at a time; `flock /tmp/sonar-full-suite.lock` around Gradle.
- Tests beside the code; Postgres-backed where the repository already does so. The submit's atomicity (no case, no outbox row
  on a failure mid-way; one of each on success) and its idempotency are each a test.

## Validation Commands

Run from this repository root, in the foreground, one at a time. They must be green after every task.

```bash
flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

`checkstyle.sh` must print `checkstyle: OK`.

## Implementation Steps

### Task 1: The mapping
- [x] Write `docs/CITIZEN-ANSWER-MAPPING.md` and the converter from a draft's `answers`, `citizenship` and `progress` to a
  `DeedPollPatch` (decision 8), with the pinned journey-field resource and a test that fails on an unmapped field.
- [x] Tests: every mapped field, every conversion (dates, booleans, lists), a refused draft naming fields, no value in any error.

### Task 2: The payment seam
- [x] `PaymentGate`, `VerifiedPayment`, the verification contract and stand-in input (decision 12), the fail-closed default, the property-gated stand-in and its chart wiring (decision 2),
  a test that no values file other than AAT and preview sets the stand-in property.

### Task 3: Submit
- [x] Migration (payment evidence and origin on the case, payment reference unique, draft → case link and submitted state).
- [x] Completeness check (13), check order (14), draft lock and replay/retention (16).
- [x] `CitizenSubmitService` and `POST /citizen/applications/{id}/submit`: owner-scoped, the 400 before payment (decision 5), the
  gate, the creation switch (decision 10), one transaction (decision 4), idempotent (decision 3), the codes in decision 11.
- [x] After commit: `CcdLinkOnCreate` and the outbox drain, outside any transaction.
- [x] Publish the operation in the OpenAPI spec (the publisher test lists the paths), with the 400, 404, 409, 503 responses
  stated in it (the published citizen spec omitted them for drafts; do not repeat that).

### Task 4: The confirmation email
- [x] Decide and implement the dispatch and visibility design (decision 15), then the notification kind, its personalisation, the template-id property, and the enqueue inside the submit's transaction
  (decisions 5 to 7). Not in `EmailTemplate`; a test proves it is not offered in the caseworker email types or the spec.
- [x] Tests: queued exactly once with the correspondence address; nothing queued on a refused or rolled-back submit; a replayed
  submit and a replayed drain send one; an unprovisioned template reports unprovisioned and does not send.

### Task 5: Docs
- [x] `CLAUDE.md`, `README.md`, `docs/CITIZEN-ANSWER-MAPPING.md`, a short `docs/CITIZEN-SUBMIT.md` (the order, the seam, the
  stand-in, prod off, what web must change), the chart values and `docs/DEPLOYMENT.md` note; the note at the top of
  `unpaid-online-applications.md`. List in the PR what web, GOV.UK Pay onboarding and the template text each still need.

## Success criteria

- With the stand-in on, a citizen's draft plus a stand-in payment becomes one case in the normal queue with one reference and
  one queued confirmation to the correspondence email; sent only after commit; a repeat creates nothing and sends nothing more.
- With no payment gate configured or creation off (prod), every submit refuses safely and writes nothing.
- Every validation command green; the mapping table and email wording ready for Steve to review in the PR.

Note: the stand-in criterion above is met in tests only; no deployed path records a stand-in payment, so AAT submits return 402 until one is added.
