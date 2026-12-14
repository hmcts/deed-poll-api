# Plan: citizens upload their evidence, api half (phase 5a)

## Overview

A citizen's supporting documents and consent letter are checked and then thrown away by deed-poll-web, because this
api has no citizen upload route (web plan `docs/plans/completed/20261213-upload-evidence-gate.md`; this repo's 2a plan
skipped "Task 4: Draft documents" for want of an agreed staging budget). So every application whose route has an
upload page stops at check your answers, and nothing can be submitted online with evidence.

This plan gives the citizen surface the draft upload that 2a's decision 8 described, built on the existing owned
staging seam (`domain/staging/OwnedStaging`, V29). At submit the draft's files are queued for its new case, and a
background job attaches them once the case is linked to CCD. It retries through an outage of CCD, CDAM or the document
store, and tells people when a file needs a person.

Web's half (phase 5b) sends the bytes here and keeps the id this api returns. Every decision below was settled by Steve
on 2026-12-14.

## Context (read these before changing anything)

- `CLAUDE.md`: "`/citizen/**` has its own chain", "Citizen submit turns a paid draft into a case", "Owned staging is a
  trusted domain seam, not a citizen upload API", "Upload content checks precede persistence", "The CDAM hash token is
  transient", "Three callers link records", "A deletion request (V48) is a fence", "A new write path must call
  `AuditTrail`", "`RateLimitFilter` belongs to `securityFilterChain` only".
- `docs/CDAM-RECOVERY.md`, especially V29's owned stages and "Concrete handoff to 03c and citizen/web work", which lists
  what a citizen adapter must do. This plan is that adapter.
- `docs/plans/completed/20261202-citizen-2a-api-drafts.md`, decision 8 and Task 4.
- `domain/staging/OwnedStaging.java`, `StagingPolicy.java`, `StageOwner.java`, `storage/StagedPayloads.java`.
- `storage/CdamDocumentUploads.java` (`continuePrepared`, `send`, `attach`, `recoverAttachment`),
  `storage/DocumentStorageStates.java` (`claimPrepared`, the state moves), `storage/CdamDocumentStore.java` (`save`: how a
  failure becomes `nothingStored` or `uncertain`), `entity/enums/DocumentStorageState.java`.
- `V29__*.sql` (the stage table, its CHECKs and the `deedpoll_preserve_stage_evidence` trigger), `V39` (document types).
- `domain/citizen/CitizenDraftService.java` (create, delete), `CitizenDraftExpiry.java`, `CitizenSubmitService.java`
  (`persist`, `markSubmitted`), `CitizenApplicationCheck.java`, `ccd/CcdLinkOnCreate.java`, `ccd/CcdLinkingTimer.java`
  (the back-off and the stop-at-first-retry pattern to copy).
- `config/RateLimitBucket.java`, `CitizenRateLimitFilter`, and the per-pod upload `Semaphore` in `RateLimitFilter`.
- `domain/deletion` (how application deletion refuses a case with retained stages) and
  `domain/documents/deletion` (`DOCUMENT_IN_USE`).

## Decisions (implement these, do not revisit)

1. **Routes.** Under `citizenFilterChain`, scoped to the caller's own unsubmitted, unexpired draft (anything else is
   the same 404 every citizen route gives):
   - `POST /citizen/applications/{id}/documents`: multipart with one file and a `field` part, plus a required
     `Idempotency-Key` header (a UUID, the stage's operation id). Answers 201 with `{id, field, name, mime_type,
     size_bytes}`. The same key and the same bytes again is 200 with the same body; the same key with different bytes is
     409 `OPERATION_REUSED`.
   - `GET /citizen/applications/{id}/documents`: the draft's live files in upload order, the same shape, so web can
     rebuild what a resumed draft holds.
   - `DELETE /citizen/applications/{id}/documents/{documentId}`: 204; an already-removed file is 204 too.
   - The wire is snake_case like the other draft operations. No checksum, operation id, expiry, subject, stage state
     or case id is ever published.
2. **`field` is one of exactly two names**: `ajuploadsupporting_multiupload_1` and
   `consentlettertolodgeonbehalfofanadult_multiupload_1`. Anything else is 400 on `field`. The stage records it (a new
   column), and it decides the document type at submit (decision 9).
3. **Accepted files are the api's existing five types**: PDF, JPEG, PNG, TIFF and Word `.docx`, checked by
   `UploadPolicy` and `UploadContentPolicy.verify` before anything is stored. Each file is at most 7 MB (7,340,032
   bytes, as `StagingPolicy` already holds drafts to). A refusal is 400 with a fixed code (`DOCUMENT_TYPE`,
   `DOCUMENT_TOO_LARGE`, `DOCUMENT_CONTENT`, `DOCUMENT_EMPTY`) and fixed prose; never the name, bytes or a parser
   diagnostic, in the answer or a log. Web narrows its own list to match (5b).
4. **Limits** (Steve), each a 409 with its own code, checked under the quota lock so racing uploads cannot pass them:
   - 10 files per field and 20 per draft (`DOCUMENT_LIMIT_FIELD`, `DOCUMENT_LIMIT_DRAFT`). This replaces
     `StagingPolicy.maxFiles`' hard-coded 10 for drafts.
   - 140 MB (146,800,640 bytes) per draft: `DOCUMENT_STAGING_DRAFT_MAX_BYTES`.
   - **210 MB (220,200,960 bytes) per citizen** across all their drafts' live files (`DOCUMENT_LIMIT_CITIZEN`, new
     `DOCUMENT_STAGING_CITIZEN_MAX_BYTES`), counted by the stage's subject over `DRAFT` stages that are not yet
     consumed, removed or expired.
   - **2 GiB (2,147,483,648 bytes) for all citizens together** (`DOCUMENT_CAPACITY`, new
     `DOCUMENT_STAGING_DRAFT_MAX_TOTAL_BYTES`), counted over every `DRAFT` stage's payload. **Draft payloads no longer
     count against `DOCUMENT_STAGING_MAX_TOTAL_BYTES`**, which keeps its meaning for generated deeds and record stages, so
     citizens can never stop a deed being prepared. `StagedPayloads.retain` learns the owner kind to do this.
   - **At most 3 open drafts per citizen**: `POST /citizen/applications` refuses a fourth with 409 `TOO_MANY_DRAFTS`,
     counting the caller's unsubmitted, unexpired drafts under a lock on the caller so two creates cannot both pass.
     Submitted applications do not count. Published on the create operation.
   - Every byte limit is a property, in `application.yaml` with the values above as defaults and in the chart's
     `values.yaml`. A setting below 1, or a citizen limit above the 2 GiB total, fails start-up when staging is on.
5. **Expiry follows the draft** (Steve; under ADR-0008 this needs the product retention owner's sign-off before prod,
   which stays outside this repo). A draft stage's `expiresOn` is fixed at admission as the draft's own 90-day cap
   (its creation plus 90 days), so a file never outlives the longest its draft can live. Deleting the draft
   (`CitizenDraftService.delete`) and expiring it (`CitizenDraftExpiry`) discard every `Staged` file the draft owns, in
   the same transaction that removes the draft. `DOCUMENT_STAGING_DRAFT_EXPIRY` is no longer read for drafts. No
   retry, save or submit ever moves `expiresOn`.
6. **Submit queues the files for the case, in its own transaction.** `CitizenSubmitService.persist` moves every
   `Staged` stage the draft owns to a new state **`Queued`**, binding its case id and its document type, and writes one
   row per file to a new `deedpoll_citizen_evidence` table (the queue, decision 7), all in the transaction that creates
   the case. If that transaction fails, nothing is queued. `Queued` never expires: `expire()` keeps selecting only
   `Staged`. A replayed submit queues nothing new.
   - **Required evidence is checked by the api too.** `CitizenApplicationCheck` refuses with 400, naming the field, an
     application whose route needs a field but whose draft holds no live file for it: the supporting documents on
     every accepted branch that reaches `/ajuploadsupporting` in the vendored journey, and the consent letter on the
     on-behalf branch. Check the vendored journey for which branches reach each page, and record it in the Done-as note. Payment start and submit share that check already, so neither
     can go ahead without the evidence.
7. **The queue: `deedpoll_citizen_evidence`**, one row per queued file: id, stage id (unique), case id, state
   (`Waiting`, `Attaching`, `Attached`, `NeedsAttention`), `attempts`, `next_attempt_at`, a lease (owner and expiry),
   `outcome` (a fixed code, decision 8) and timestamps. No file name, uid or bytes. It holds case data by reference only,
   is honoured by the deletion fence (`DeletionFenceSql`), and goes with its case.
8. **The job: `CitizenEvidenceAttachment`**, a timer on every pod (`CITIZEN_EVIDENCE_ATTACH_INTERVAL`, `PT1M`) that
   exists only while staging is enabled. It shares the scheduling pool, refuses a caller transaction, never throws (one
   WARN naming the exception class only), claims rows `FOR UPDATE SKIP LOCKED` with a lease, at most
   `CITIZEN_EVIDENCE_ATTACH_BATCH` (25) a run. For each due row:
   - **The case is not linked to CCD yet**: the row waits. This costs no attempt.
   - Otherwise it promotes the stage through `OwnedStaging` (`Queued` to `Promoting`, the document row created as
     `reserve` does), then sends and attaches through `CdamDocumentUploads`, then verifies the stored bytes by read-back.
     The outcome is decided by **reading the document row's state afterwards**, never from the exception:
     - `Attached` and verified: the stage is `Consumed` (bytes deleted, as today) and the row is `Attached`.
     - `Uploaded` or `AttachUncertain`: the bytes are in CDAM and only the attach is missing. This is retried by
       resubmitting the attach event alone (a new `CdamDocumentUploads` entry point that claims only those two states and
       never sends the file again). Each retry counts an attempt.
     - `Failed` (CDAM refused, or the tokens failed before anything was sent), `UploadUncertain` after its two sends
       (CLAUDE.md's rule stands: never a third), or a read-back that does not match: **`NeedsAttention`** at once, the
       bytes kept.
     - A lease that expired mid-promotion: re-read the document row and apply the same rules. `UploadPending` with an
       attempt spent is treated as `UploadUncertain`.
   - **A run stops at its first temporary outcome**, as the CCD linking sweep does, so an outage of CCD, CDAM or the
     document store costs one file per run, not every file.
   - **Back-off**: the next attempt waits `CITIZEN_EVIDENCE_RETRY_AFTER` (`PT1M`) times the attempts so far, capped at
     `CITIZEN_EVIDENCE_MAX_RETRY_AFTER` (`PT1H`). After `CITIZEN_EVIDENCE_MAX_ATTEMPTS` (15, about 8.5 hours) the row is
     `NeedsAttention`, so a working day's outage leaves files waiting, not failed.
   - **`NeedsAttention` tells people**, after commit: one WARN naming the queue row's id and its outcome code only (the
     line to alert on), and one case note per case per run, "N files the applicant uploaded could not be attached to
     this case automatically. They are kept and can be retried." Nothing goes back to the citizen, who has paid and
     has a reference.
   - **A staff retry**: `POST /caseworker/citizen-evidence/{id}/retry`, `REPAIR_CCD`, `@AuditedAs`, moves a
     `NeedsAttention` row back to `Waiting` with its attempts reset, **only** when its document row is `Uploaded` or
     `AttachUncertain` (the attach alone again), or when the stage is still `Queued`. Anything else is 409
     `NEEDS_INVESTIGATION`, pointing to `docs/CDAM-RECOVERY.md`. Admin's screen for it is a later piece of work; this plan
     publishes the operation only.
9. **Document types.** `ajuploadsupporting_multiupload_1` files become "Other Supporting Document"
   (`ef440e46-1d5f-5f3e-9c3e-604a2eeee6c8`, V39). Consent letters become a **new type, "Consent letter to lodge on
   behalf of an adult"**, seeded by a new migration with a fixed UUID, empty `applicableMaritalStatuses` and
   `applicableTypes`, `WHERE NOT EXISTS` by name, as V39 does. Both directions are `Incoming`. The mapping from field to
   type is stated once in Java.
10. **Audit and logging.**
    - Upload and removal record `CITIZEN_DOCUMENT_UPLOADED` and `CITIZEN_DOCUMENT_REMOVED` under `AuditActor.citizen(uid)`
      on the draft, with the field name as the field and no value: never the file name, size, type or checksum.
    - Promotion's `DOCUMENT_UPLOADED` on the case uses `AuditActor.citizen(uid)`, not `OwnedStaging.reserve`'s current
      `new AuditActor(subject, subject, false)`, which would put the uid in the name column.
    - `CITIZEN_EVIDENCE_QUEUED` (count only) under the citizen at submit; `CITIZEN_EVIDENCE_RETRIED` under the staff member.
    - Never log a uid, a file name, a token, bytes or a CDAM response body. Logs use `CitizenCaller.logId()` and queue or
      stage ids only.
11. **Rate limits.** A new `citizen-document-write` bucket (60 per 10 minutes) for the upload and delete routes, and the
    GET in `citizen-draft-read`, all in `RateLimitBucket` so `RateLimitRoutesTest` and the 429 publication follow.
    Uploads also take the existing per-pod in-flight upload `Semaphore`. Nothing ahead of the rate filter reads the
    multipart body.
12. **Deletion.**
    - Application deletion refuses a case with a `Queued` or `Promoting` stage, or a queue row not `Attached`, in the way
      it already refuses retained draft promotions. It names the evidence in the refusal, never a file name.
    - Staff document deletion already refuses a `Promoting` stage's document (`DOCUMENT_IN_USE`); leave that as it is.
    - A deleted draft's payment rows rule (no cascade) is unchanged.
13. **Configuration stays off.** The chart's default keeps `DOCUMENT_STAGING_ENABLED` false. Switching it on in AAT is a
    flux change made after this merges, by Steve, not in this repo. With staging off, the three document routes answer
    503 `DOCUMENT_UPLOAD_UNAVAILABLE`, and the create limit (decision 4) still applies. **Demo cannot enable it**
    (`OwnedStaging` requires CDAM and demo uses the filesystem store); say so in the docs rather than changing the guard.

## Constraints

- **Run Gradle in the foreground** with a 600000 ms timeout, never in the background. Before starting one, check
  `pgrep -f 'gradlew|GradleWorkerMain'` and wait if another build is running. If a build outlives the cap, stop and
  record it.
- **Never edit a committed Flyway migration**, and never edit a V-file once its preview has deployed (previews migrate
  AAT's database). Take the next free number when the migration is written (V65 is the latest at this plan's base), and
  never reserve one. The V29 CHECKs and the evidence trigger are replaced in the new migration (allowing `Queued`, with
  case id and type id set and document id null, and the moves `Staged` to `Queued` and `Queued` to `Promoting`). Every
  other move the trigger refuses today it still refuses.
- No live CCD, CDAM, IDAM or payment calls in any test: WireMock and the existing stubs only.
- No citizen DTO may depend on a caseworker one (`NamespaceSeparationSecurityTest`).
- Do not weaken `UploadContentPolicy`, the POI limits or any existing staging rule for record owners.
- A container or Testcontainers timeout is an environment failure: re-run once, then record it rather than changing tests.

## Development Approach

- One task at a time, in order. Commit after each, with a message naming it.
- Tests first for every rule: ownership, the limits, expiry with the draft, the state moves, and each outcome of the job.
- Postgres-backed tests for every SQL statement and the trigger. A unit test with a mocked repository proves nothing
  about a lock or a CHECK.

## Validation Commands

Run from this repository root, in the foreground, one at a time. They must be green after every task.

```bash
JAVA_TOOL_OPTIONS=-XX:UseSVE=0 TESTCONTAINERS_RYUK_DISABLED=true flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

`checkstyle.sh` must print `checkstyle: OK`. In a fresh worktree run `./gradlew writeCheckstyleConfig` once first.

## Implementation Steps

### Task 1: Schema and the staging limits
- [x] The migration: the stage's `field` column, the `Queued` state with its CHECKs and trigger moves, the
  `deedpoll_citizen_evidence` table with its indexes, and the consent letter document type (decisions 2, 6, 7, 9).
- [x] `StagingPolicy` and `StagedPayloads`: per-field, per-draft, per-citizen and all-citizen limits, draft payloads
  outside the shared cap, the draft's 90-day cap as expiry, and start-up validation (decisions 4 and 5).
- [x] Tests (Postgres): every limit at its edge and one over; two concurrent uploads that would together pass a limit
  (one refused); a deed preparation still admitted when the citizens' total is full; the trigger allowing exactly the
  new moves and refusing a rewrite of a `Queued` row's case or type; expiry fixed at admission.
  Done as: V66 (`field`, `Queued`, the trigger's two new moves, `deedpoll_citizen_evidence` with its deletion-fence
  trigger, and the consent letter type `6f0d2c1e-4b8a-5e37-9a51-3c2d7e8f9b40`). The queue's stage reference cascades
  rather than restricts, because application deletion's finalisation deletes the case's stages before the case row.
  `EvidenceField` is the one field-to-type mapping. `OwnedStaging.admit(owner, field, …)` locks the draft `FOR SHARE`,
  then checks field, draft, citizen and all-citizen limits under the quota lock (`StagingLimitError`/`StagingRefusal`),
  and fixes `expiresOn` at the draft's `created_at` + 90 days. `StagedPayloads.Pool` keeps draft payloads out of the
  shared cap. `DOCUMENT_STAGING_DRAFT_EXPIRY` is gone. Tests: `DraftStagingTest`.

### Task 2: The citizen routes
- [x] The three document routes (decision 1), the field check, the content checks and refusal codes (decisions 2 and 3),
  idempotency by `Idempotency-Key`, the 503 while staging is off, and the 3-draft limit on create (decision 4).
- [x] Draft delete and expiry discard the draft's `Staged` files (decision 5).
- [x] The rate-limit bucket and the semaphore (decision 11); the audit actions (decision 10).
- [x] Tests: another citizen's draft, a submitted draft and an expired one are 404 on all three routes; S2S alone is
  401; a crafted `field` is 400; a renamed `.exe` declared as PDF is 400 `DOCUMENT_CONTENT`; a replay is 200 and a
  reused key with other bytes is 409; the fourth draft is 409 and a submitted one does not count; delete and expiry
  leave no payload; no file name in any log line or audit row (captured logs and the audit tables).
  Done as: `CitizenDocumentController` over `domain/citizen/CitizenDocumentService`, which checks in a fixed order
  (staging on, else 503 `DOCUMENT_UPLOAD_UNAVAILABLE`; the caller's live draft; the key; the field; empty, type, 7 MB,
  `UploadContentPolicy`) and answers `DocumentError {error, code}` from `CitizenDocumentRefusal`. A file name is made
  storable rather than refused (last path segment, no control characters, at most 255, else "document"). The key is
  optional at binding so a missing one is the same 400 on `Idempotency-Key` as a malformed one, after the 503. A
  replay of a key whose file was since removed is 409 `OPERATION_REUSED`, not a 200 for a file that is gone.
  `OwnedStaging` gains `admitDraft` (the replay flag, and an audit hook inside the admission's transaction),
  `draftFiles` and `removeDraftFile` (draft locked `FOR SHARE` first); the replay mismatch is
  `StagingOperationReusedError`, still a `ConflictError` for record owners. `CitizenApplicationRepository` discards a
  deleted or expired draft's `Staged` files in the delete's own statements; `MAX_DRAFTS` is 3. `MaxUploadSizeExceeded`
  on `/citizen/**` answers `DOCUMENT_TOO_LARGE`. The semaphore is now `config/UploadsInFlight`, one bean shared by
  both chains' filters. Tests: `CitizenDocumentControllerTest`, `CitizenUploadInFlightTest`, plus the 503 and the
  draft limit in `CitizenApplicationControllerTest`; route counts in `RateLimitRoutesTest`,
  `OpenAPICitizenSecurityTest` and `OpenAPIPublisherTest` restated; dashboard and submit tests no longer open more
  than three drafts for one citizen.

### Task 3: Submit queues the evidence
- [x] `persist` queues the files and writes the queue rows in its transaction; a replay queues nothing; the required
  evidence check in `CitizenApplicationCheck` (decision 6).
- [x] Tests: a submit that fails after the gate queues nothing and leaves the files `Staged`; payment start and submit
  each refuse a route missing its required field; the on-behalf route needs both fields and the own-name route only one.
  Done as: `repository/CitizenEvidenceRepository` (`heldFields`, and `queue`: one statement moving the draft's
  `Staged` stages to `Queued` with the case id and `EvidenceField`'s type, inserting a `Waiting` row each, `MANDATORY`).
  The journey, read from deed-poll-web origin/master 545b921 (2026-12-14): every adult branch reaches
  `/ajuploadsupporting` (via `/citizenshipsection` and `/ajuploadsupportinginfo`), and only `/ajyourself`'s on-behalf
  answer reaches `/consentlettertolodgeonbehalfofanadult` (the minor branch reaches supporting too, but minors are
  refused). So `CitizenApplicationCheck.patchOf(draft, json, held)` requires supporting documents always and the consent
  letter on the on-behalf branch, each a 400 "Upload at least one file" on its field, merged with the completeness
  errors; payment start and submit both pass the held fields. The rule is unconditional: with staging off no draft can
  hold a file, so no citizen can pay or submit until staging is on (web already stops these routes at check your
  answers). Submit re-asks the evidence rule under its `FOR UPDATE` draft lock (removal locks `FOR SHARE`), then
  queues after the confirmation row and records `CITIZEN_EVIDENCE_QUEUED` on the draft, owned by the case, with the new
  allowlisted `fileCount` detail only. Every live file is queued, including a consent letter left on a branch that no
  longer needs it, as decision 6 says. `CitizenAnswerMapping` and `docs/CITIZEN-ANSWER-MAPPING.md`/`CITIZEN-SUBMIT.md`
  no longer say drafts hold no documents. Tests: `CitizenSubmitEvidenceTest` (queueing, replay, a forced failure of the
  transaction's last write, `PAYMENT_ALREADY_USED`, every branch's requirement), a payment-start refusal in
  `CitizenPaymentControllerTest` and `CitizenPaymentServiceTest`; `CitizenSubmitTestBase.createDraft` now stages the
  route's evidence directly. `OwnedStagingTest`'s shared-cap test now measures the shared pool as the cap does, since
  draft payloads left by other tests are outside it.

### Task 4: The attachment job
- [x] `CitizenEvidenceAttachment` and the attach-only entry point in `CdamDocumentUploads` (decision 8).
- [x] Tests (WireMock for CCD and CDAM, Postgres): an unlinked case waits without spending an attempt; a clean run
  attaches, verifies and consumes; CDAM timing out on both sends ends `NeedsAttention` with no third send; CDAM
  refusing is `NeedsAttention` at once; an attach that fails is retried by resubmitting the event without resending the
  file; the run stops at the first temporary outcome; the back-off schedule and the cap; a lease that expired
  mid-promotion; two pods racing one row (one wins); one WARN and one case note per case per run; the read-back
  mismatch keeps the bytes.
  Done as: `domain/citizen/CitizenEvidenceAttachment` (bean only while staging is on; `deedpoll.citizen.evidence.*`:
  `attach-interval`, `attach-initial-delay`, `attach-batch`, `retry-after`, `max-retry-after`, `max-attempts` and
  `lease`, PT10M, so a claim outlasts one file's upload, attach and read-back). It claims one row at a time
  (`CitizenEvidenceRepository.claimNext`: `Waiting` and due, or `Attaching` with an expired lease, only on a live case
  with a CCD reference, `FOR UPDATE OF q SKIP LOCKED`), so an unlinked case's rows are never claimed and spend
  nothing. Every settle is conditional on the lease owner and `Attaching`. `OwnedStaging` gains `reserveQueued`
  (case then stage, `Queued` to `Promoting` with an `UploadPending` row, `DOCUMENT_UPLOADED` under
  `AuditActor.citizen`; `reserve` now uses the citizen actor for any draft owner too), `uploadQueued` and
  `readBackQueued` (`CONSUMED`, `MISMATCH` keeping the payload, `UNREADABLE` as temporary). `CdamDocumentUploads`
  gains `uploadQueued` and `attachQueued` (claims only `Uploaded`/`AttachUncertain`, via
  `DocumentStorageStates.claimAttach`, and never sends the file); on these two paths an event that never reached
  the submission (`NotSubmitted`, a CCD start or token outage) leaves the row `Uploaded` instead of `Failed`, so a CCD
  outage between upload and attach is retried rather than needing a person. Outcome codes: `STORAGE_FAILED`,
  `UPLOAD_UNCERTAIN`, `READ_BACK_MISMATCH`, `ATTEMPTS_EXHAUSTED`, `UNEXPECTED_STATE`. Note: with the decided
  `PT1M` retry-after and `PT1H` cap, 15 attempts span about 1 h 45 min, not the 8.5 hours decision 8 states (that
  figure is CCD linking's, whose retry-after is `PT5M`); `CITIZEN_EVIDENCE_RETRY_AFTER=PT5M` gives 8.5 hours.
  Tests: `CitizenEvidenceAttachmentTest` (14, including an unsubmitted attach kept and an unreadable read-back).

### Task 5: Staff retry, deletion and the published contract
- [x] The retry operation and its 409 (decision 8); application deletion's refusal (decision 12).
- [x] OpenAPI: the three routes under `CitizenAuthorization`, every response named in decisions 1 to 4, `TOO_MANY_DRAFTS`
  on create, and the staff retry under the caseworker area. Admin's and web's copied specs need a refresh after this.
- [x] Docs: a new `docs/CITIZEN-DOCUMENTS.md` (routes, limits, the queue and job, outcomes, alerting on the WARN, the
  retry, demo's limitation, the open ADR-0008 sign-off); `docs/CDAM-RECOVERY.md` (the citizen adapter now exists, and
  the queue's states); `docs/DEPLOYMENT.md` and `docs/RATE-LIMITS.md` (every new setting and the bucket); `CLAUDE.md`
  (rewrite "There are no draft documents" and "Owned staging is … not a citizen upload API" to say what is true now,
  the layout table, the citizen section).
  Done as: `domain/citizen/CitizenEvidenceRepairs` behind `CaseworkerCitizenEvidenceController`
  (`POST /caseworker/citizen-evidence/{id}/retry`, `REPAIR_CCD` before any read, `@AuditedAs(CITIZEN_EVIDENCE_RETRIED)`,
  new entity type `CitizenEvidence`). One conditional statement (`CitizenEvidenceRepository.retry`) repeats the rule:
  `NeedsAttention` and either the stage still `Queued` or the document `Uploaded`/`AttachUncertain`, on a live unfenced
  case. It resets the attempts, clears the outcome and is due now, in one transaction with the audit event
  (`fromState`, `toState`, `outcome`). Refusals are 409 `CitizenEvidenceError {error, code}`: `NOT_NEEDING_ATTENTION`
  (also the lost race) or `NEEDS_INVESTIGATION` (pointing to `docs/CDAM-RECOVERY.md`). An unknown id, a non-UUID or a
  fenced case is 404. Application deletion asks `DeletionAdmissionRepository.hasUnattachedCitizenEvidence` before the
  retained-bytes guard and refuses `CITIZEN_EVIDENCE_UNRESOLVED`. OpenAPI: create publishes 201/400/409
  `TOO_MANY_DRAFTS` (the document routes' responses were published in Task 2), the retry publishes 200/403/404/409, and
  `OpenAPICitizenSecurityTest.evidenceContractIsPublished` pins both. `WriteEndpointAuditCoverageTest` now counts 41/37.
  Tests: four retry tests in `CitizenEvidenceAttachmentTest` over MockMvc (an exhausted attach retried and attached
  with one upload, a never-promoted stage, refused and mismatched files refused, the gate), plus three refusals and
  one admission in `ApplicationDeletionServiceTest`. Docs: `docs/CITIZEN-DOCUMENTS.md` (new; it states the 1 h 45 min
  that the defaults give, and `PT5M` for 8.5 hours, as a choice to make before switching staging on),
  `CDAM-RECOVERY.md`, `DEPLOYMENT.md`, `RATE-LIMITS.md`, `APPLICATION-DELETION.md` and `CLAUDE.md`.

## Success criteria

- A citizen can upload, list and remove files on their own draft within the agreed limits, and nothing else's.
- A paid submit queues its files with the case, and they are attached to the case once it is linked to CCD, retrying
  through an outage and never sending a file a third time.
- A file that cannot be attached is kept, alerted on and noted on the case, and staff can retry the safe cases.
- Citizens' uploads can never block a deed preparation.
- Every validation command green.
