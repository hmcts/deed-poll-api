# Plan: resend a sent Gazette batch (deed-poll-api)

## Overview

Once a Gazette batch is **Sent** the service treats it as final, and if the Gazette does not download the spreadsheets
before Notify's links expire (4 weeks in prod) nothing inside the service can put it right. The spreadsheets are built
in memory and never stored; only each file's size and SHA-256 are kept (`GazetteInput`: "held only in the originating
operation's memory, never persisted").

This plan implements ADR-0013 (`deed-poll-documentation`, `decisions/0013-gazette-spreadsheets-are-kept-so-a-sent-batch-can-be-resent.md`,
hmcts/deed-poll-documentation#16), decided by Steve on 2026-12-03:

1. **Keep the prepared spreadsheets** with the batch's send record, and delete them after a fixed period (90 days).
2. **A Team leader or Delivery Manager can resend a Sent batch**: a new email with fresh download links to **the same
   files**, to the Gazette recipient currently saved, confirmed by the caller, recorded on the batch and on every case in
   it. The cases, their reservations and their "date notice sent" are untouched.

The admin screen is a separate plan in `deed-poll-admin` (`docs/plans/20261203-gazette-resend.md`), run after this one
is published.

## Context

`P/` is `src/main/java/uk/gov/hmcts/reform/deedpoll/`; `T/` is `src/test/java/uk/gov/hmcts/reform/deedpoll/`. Read
`CLAUDE.md` before starting, in particular the rules on Flyway, audit, rate limiting, security events, the Gazette
request ledger ("Gazette request evidence (V34) is separate from successful V31 history"), the outbox and ADR-0007.

- **The send path**: `P/domain/gazette/GazetteDelivery.java` (`deliver`: `notify.prepare(...)`, `ledger.startSend(claim,
  evidence)`, `notify.send(...)`, then `ledger.sent`/`uncertain`/`providerRefused`/`expire`), `P/notify/GazetteNotify.java`
  (`prepare(GazetteRequest, List<GeneratedGazetteSpreadsheet>)` encodes the files into Notify upload tokens with the
  row's **frozen** retention; `send` is a single non-replaying POST), `P/domain/gazette/GazetteRequestLedger.java`
  (`admit`, `startSend`, `sent`, `uncertain`, `providerRefused`, `expire`, `requireFiles`, the committed-transaction
  rule), `P/domain/gazette/GazetteRequest.java`, `GazetteRequestState.java`, `GazetteFileEvidence.java`,
  `GazetteInput.java`, `GazetteSpreadsheet.java`, `GeneratedGazetteSpreadsheet.java`, `GazetteConfiguration.java`
  (`forGroups` throws `GAZETTE_UNAVAILABLE` unless enabled and Notify is provisioned), `GazetteRefusal.java`,
  `GazetteRecovery.java` (a bounded scan every minute, which never calls a sender).
- **Storage**: `P/repository/GazetteRequestRepository.java`; `src/main/resources/db/migration/V34__gazette_request_ledger.sql`
  (`deedpoll_gazette_request`, `_case`, `_file` with `byte_size` and `sha256`, and the reservation table).
  `P/domain/staging/OwnedStaging.java` and V26's deed preparation (`CHECK (encode(sha256("content"), 'hex') = "checksum")`)
  are the precedent for bytes held with a checksum.
- **HTTP**: `P/api/caseworker/controller/CaseworkerGazetteRequestsController.java` (`POST /caseworker/gazette-notices`
  with `@AuditedAs(AuditAction.GAZETTE_NOTICE_SENT)` and an `Idempotency-Key`; `GET /caseworker/gazette-notices/{batchId}`
  and `/cases`; `GET /caseworker/gazette-notice-requests`), DTOs in `P/api/caseworker/dto/` (`GazetteStatusResponse`,
  `SubmitGazetteRequest`), `P/api/GazetteError.java`, `P/domain/audit/AuditAction.java`.
- **Guards**: `P/config/RateLimitBucket.java`, `docs/RATE-LIMITS.md`, `T/config/RateLimitRoutesTest.java`;
  `T/.../WriteEndpointAuditCoverageTest.java`; `P/config/SecurityConfiguration.java` and `P/domain/auth/RoleCapabilities.java`
  (`ACCESS_GAZETTE`: Team leader and Delivery Manager); the OpenAPI classes `OpenAPIForbiddenResponses` and
  `OpenAPIRateLimits`.
- **Tests**: `T/config/AbstractPostgresContainerTest.java`, the Gazette tests beside `GazetteDelivery`, WireMock for Notify,
  `T/auth/StubIdam.java`.
- `docs/GAZETTE-RECOVERY.md`, which this plan extends.
- The sent-batch history that makes a batch final is V31 (`deedpoll_gazette_notice_batch`); a resend writes none of it.

## Decisions (implement these, do not revisit)

1. **Store the files at send.** A new table holds each batch's prepared workbook bytes, one row per `(batch_id, kind)`,
   with the existing `_file` row's `sha256` as its checksum: `CHECK (encode(sha256("content"), 'hex') = sha256)`,
   `expires_at` (not null, indexed) and a foreign key to `deedpoll_gazette_request`. The rows are written **in the same
   transaction that commits send authority** (`GazetteRequestLedger.startSend`), so a batch that reaches Sending always
   has its files, and one that cannot store them never sends. Not on a NotSent or Preparing batch.
2. **Keep them for `deedpoll.gazette.file-retention-days`** (`GAZETTE_FILE_RETENTION_DAYS`, default **90**, 1 to 365,
   refusing start-up otherwise), counted from the day the batch was sent. `expires_at` is set when the batch is sent and
   **not moved by a resend**. A bounded sweep deletes expired rows: modelled on `P/domain/deletion/DeletionCleanupTimer.java`,
   `FOR UPDATE SKIP LOCKED`, a batch size and an interval (`GAZETTE_FILE_EXPIRY_BATCH_SIZE`, 50;
   `GAZETTE_FILE_EXPIRY_INTERVAL`, `PT1H`), **on by default** and switched off only by `GAZETTE_FILE_EXPIRY_ENABLED=false`.
   It runs whether or not `GAZETTE_ENABLED` is true, like `GazetteRecovery`. It logs counts only. Reads refuse an expired
   row whether or not the sweep has reached it.
3. **The resend is its own record**, not a second request row and not a re-send of the first: a new table
   `deedpoll_gazette_resend` with its own `id`, `batch_id` (the Sent batch), `request_id` (the caller's
   `Idempotency-Key`, unique), a payload hash, who and when (`submitted_by_id`, `submitted_by_name`, `submitted_at`), the
   **frozen** recipient email and revision, template id, reply-to id and retention weeks, its own lease, state
   (`Preparing`, `Sending`, `Sent`, `NotSent`, `Uncertain`, with V34's invariants for `send_started_at`, `settled_at`,
   `failure_code`, `provider_notification_id`, `template_version`) and a unique index allowing **one live resend
   (Preparing or Sending) per batch**. The Sent batch's own row, its reservations, `deedpoll_gazette_notice_batch` history
   and every case's `dateNoticeSentToLondonGazette` are **never written** by a resend.
4. **The resend's delivery configuration is frozen at its admission**, from the current settings and `GazetteConfiguration`
   (so a resend after the retention change gets the current 4 weeks and the current template ids), not from the original
   batch. The variant is chosen from the batch's adult and minor counts, as `forGroups` does.
5. **The recipient is the saved Gazette recipient**, and the caller states the revision they saw: the body carries
   `recipientRevision`, and a different current revision is a 409 `RECIPIENT_CHANGED` that sends nothing (the same guard
   as the send's recipient revision).
6. **Only a Sent batch can be resent.** Otherwise 409 `BATCH_NOT_SENT` (NotSent starts again with a fresh review; Uncertain
   is investigated first, ADR-0007). No stored files (expired, deleted, or the batch was sent before this change) is 409
   `FILES_UNAVAILABLE`. A live resend already running is 409 `RESEND_IN_PROGRESS`. A reused key with different content is
   409 `REQUEST_KEY_REUSED`; the same key with the same content answers the existing resend's status and sends nothing.
   Gazette not enabled or not provisioned is 503 `GAZETTE_UNAVAILABLE`, as for a send.
7. **The send follows the existing rules exactly** (ADR-0007): commit the resend's `Sending` state with its file evidence
   before the one Notify call; only 400, 403 and 429 prove it was refused (`NotSent`, `PROVIDER_REFUSED`); anything else,
   and any expired `Preparing` or `Sending` lease, settles `Uncertain` and **is never retried automatically**. The recovery
   sweep (`GazetteRecovery`) settles expired resends too and never calls a sender.
8. **Recording.** `AuditAction.GAZETTE_NOTICE_RESENT` through `AuditTrail` (field names and the batch id, never values), and
   `@AuditedAs` on the route. On `Sent`, **one case note on each case in the batch** ("London Gazette publication email
   resent."), written with the resend's own transaction, as `GazetteRequestLedger` writes its notes. An uncertain or
   not-sent resend writes its note too, in the existing words.
9. **Capability and surface.** `ACCESS_GAZETTE`, checked before anything is read, exactly as for a send. A caseworker, a
   judge and a legacy admin get 403. `RATE_LIMIT_MODE` applies as for the other Gazette routes (a route added to
   `RateLimitBucket` and to `RateLimitRoutesTest`).
10. **The operations**, in `CaseworkerGazetteRequestsController`:
    - `POST /caseworker/gazette-notices/{batchId}/resends`, body `{recipientRevision}`, header `Idempotency-Key`:
      202 with the resend's status, or 200 for a repeat.
    - `GET /caseworker/gazette-notices/{batchId}/resends`: the batch's resends, newest first, each `{resendId, state,
      submittedAt, submittedBy, recipientEmail, sentAt, failureCode}`.
    - `GET /caseworker/gazette-notices/{batchId}/resends/{resendId}`: one resend's status (the recovery page's check).
    - `GazetteStatusResponse` gains `filesAvailableUntil` (nullable), so admin can offer the resend only while there are
      files, and `resendCount`.
11. **Never log a recipient, a file, a Notify token or provider text**, and expose no ledger projection, claim, file bytes
    or provider response in any DTO (the existing Gazette rule).

## Development Approach

- One task at a time, in order. Commit after each with a message naming it.
- **Tests first** for every rule above, against real Postgres (`AbstractPostgresContainerTest`) and WireMock for Notify.
- **Take the next free Flyway number** when each migration is written (V54 is the highest at `301e57f1`; Aspen may add
  one first), never reserve one, and never edit a V-file once its preview has deployed.
- `docs/GAZETTE-RECOVERY.md` and `CLAUDE.md` are updated in the same change as the code they describe (Task 6).

## Validation Commands

Run from this repository root, **in the foreground**, never two Gradle builds at once. They must be green after every
task. Baseline: master `301e57f1`.

```bash
export TESTCONTAINERS_RYUK_DISABLED=true JAVA_TOOL_OPTIONS=-XX:UseSVE=0
flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

## Implementation Steps

### Task 1: Store the files when a batch is sent
- [x] The migration for the file-content table (decision 1) and its repository methods in `P/repository/GazetteRequestRepository.java`.
- [x] `GazetteRequestLedger.startSend` takes the prepared files and writes their bytes with the evidence in the same
  transaction; `GazetteDelivery.deliver` passes them. A failure to store prevents the send (nothing is sent).
- [x] `GAZETTE_FILE_RETENTION_DAYS` (decision 2) in `application.yaml`, read once and range-checked at start-up.
- [x] Update the `GazetteInput` javadoc, which says nothing is persisted, to say what is now true.
- [x] Tests: the bytes round-trip and match their `sha256`; a NotSent batch stores none; a storage failure sends nothing
  and leaves the batch NotSent; an out-of-range retention refuses to start.

### Task 2: Delete the files after the retention period
- [x] The bounded sweep (decision 2), in `P/domain/gazette/`, with its properties.
- [x] Tests: it deletes only expired rows; two concurrent runs never delete one row twice; it runs with `GAZETTE_ENABLED`
  false; it is on by default and off when switched off; reads refuse an expired row the sweep has not reached.

### Task 3: The resend record and its admission
- [x] The migration for `deedpoll_gazette_resend` (decision 3), its repository methods and a `GazetteResend` record.
- [x] `P/domain/gazette/GazetteResends.java`: admission under the batch's lock, in its own committed transaction, applying
  decisions 4 to 6 in a fixed order with the refusal codes added to `GazetteRefusal.Code`. Idempotent repeats.
- [x] Tests for every refusal and for the repeat, including two concurrent admissions of one batch (one wins, the other is
  `RESEND_IN_PROGRESS`) and that the original batch's row, reservations, history and every case's date are unchanged.

### Task 4: Deliver, settle and recover a resend
- [x] `GazetteResends` delivery reusing `GazetteNotify.prepare`/`send` with the resend's frozen configuration (decision 7),
  the ledger-style commit-before-send, the unknown-outcome handling, and `GazetteRecovery` extended to settle expired
  resends.
- [x] The per-case notes and the audit event (decision 8).
- [x] Tests: a resend of an adult-only, a minor-only and a mixed batch each uses its own template; the email carries the
  stored bytes (hash-compared against the original `sha256`); 400/403/429 give NotSent; a 5xx or timeout gives Uncertain
  and is never retried; an expired lease settles as the original does; notes and audit are written exactly once.

### Task 5: The HTTP surface
- [x] The three operations and the `GazetteStatusResponse` fields (decision 10), the request and response DTOs, the new
  `AuditAction` and `@AuditedAs`, the `RateLimitBucket` route and its test, and the OpenAPI classes so the refusals and
  the 403 and 429 are published and `openapi.json` is regenerated.
- [x] Security tests: Team leader and Delivery Manager allowed; caseworker, judge and legacy admin 403 before any read; no
  token 401; `GAZETTE_ENABLED=false` is 503 `GAZETTE_UNAVAILABLE`.
- [x] `WriteEndpointAuditCoverageTest` and `NamespaceSeparationSecurityTest` stay green.

### Task 6: Documentation and final measurement
- [x] `docs/GAZETTE-RECOVERY.md`: the resend, the stored files and their period, what each state of a resend means, the
  new settings, and that an expired link before the files are deleted is now a resend, after that it goes outside the
  service.
- [x] `CLAUDE.md`: the Gazette request evidence paragraph, the file storage and expiry, the resend record, and the rule that
  a resend never writes the batch's own row, reservations, history or any case date.
- [x] Record the final `./gradlew build` results against the baseline in this file.
  Final (2026-12-03): `./gradlew build` BUILD SUCCESSFUL (unit and integration green); `checkstyle.sh .` OK;
  `git diff --check` clean. Baseline master `301e57f1` was green. The only fix in this task was
  `OpenAPIPublisherTest`, whose Gazette status fields and path list needed the Task 5 additions.

## Success criteria

- A Team leader or Delivery Manager can resend a Sent batch while its files are held; the email carries exactly the
  original files with fresh links; nothing about the cases changes; every resend is audited and noted; an unknown outcome
  is never retried; expired files are deleted and a resend then refused; every validation command is green.

## Not in this plan

- The admin screen (`deed-poll-admin`, its own plan), and any limit on how many times a batch is resent (none, by decision).
- A resend of a NotSent or Uncertain batch, and any change to how a first send works beyond storing its files.
