# Citizen evidence uploads

How a citizen's supporting documents, consent letters and evidence for a request to the court get from deed-poll-web
into a case (plan `docs/plans/20261214-citizen-5a-api-evidence-uploads.md`, settled by Steve on 2026-12-14; the fourth
field from plan `docs/plans/20261217-citizen-court-consideration.md`). Web's half is phase 5b.

In short: web uploads each file to the citizen's **draft**, where it is held as an owned stage (V29, extended by V66).
A paid submit **queues** the draft's files for the new case. A background job **attaches** each one through CDAM
once the case is linked to CCD, retrying through outages. A file that cannot be attached is **kept**, raised in an
alert and noted on the case, and staff can retry it where that is safe.

## Routes

All three are under `citizenFilterChain`: an S2S token from `deed_poll_web` plus the citizen's own bearer. They act
only on the caller's own unsubmitted, unexpired draft. Another citizen's draft, a submitted one, an expired one and
an unknown id all get the same 404. The wire is snake_case.

| Operation | Answer |
|---|---|
| `POST /citizen/applications/{id}/documents` | multipart: one `file` part, one `field` part, a required `Idempotency-Key` header (a UUID, one per file). 201 `{id, field, name, mime_type, size_bytes}`. The same key and the same bytes again is 200 with the same body, and nothing is stored. The same key with other bytes, or for a file since removed, is 409 `OPERATION_REUSED`. |
| `GET /citizen/applications/{id}/documents` | the draft's live files, oldest first, in the same shape |
| `DELETE /citizen/applications/{id}/documents/{documentId}` | 204, and 204 again for a file already removed |

The routes never publish a checksum, operation id, expiry, subject, stage state or case id. The upload's OpenAPI
publishes its multipart body (`file`, and `field` as an enum of the four names below, both required) and
`Idempotency-Key` as required, because a request without one is always a 400.

`field` takes exactly four values: `ajuploadsupporting_multiupload_1` (filed as "Other Supporting Document"),
`consentlettertolodgeonbehalfofanadult_multiupload_1` (filed as "Consent letter to lodge on behalf of an adult", V66,
`6f0d2c1e-4b8a-5e37-9a51-3c2d7e8f9b40`) and `minorsconsentletter_multiupload_1` (filed as "Minors Consent Letter
(16-17 years)", the V47 type the Power App uses, `84a9c547-5ea7-5413-b032-fca38c2113ba`; V67 widened the stage's field
CHECK for it), and `courtconsiderationdocuments_multiupload_1` (filed as "Evidence for a request to the court", seeded
by V69 with the fixed id `052f5cf9-2a97-50d6-b868-26956c12dfdf`, UUIDv5 in V47's URL namespace, any case type and
marital status; V69 widened the stage's field CHECK to the four names). The fourth is the optional upload web shows when
the citizen ticks a reason on "Is there anything you want the court to consider?" (`docs/CITIZEN-SUBMIT.md`); its
files count toward the draft's limits like any other field's. Every value is accepted on any draft: the route is not branch-aware. Anything else is 400 on `field`. `domain/staging/EvidenceField` is the only
place that maps a field to its document type.

### Refusals

Each refusal has a fixed code and fixed wording. No refusal ever echoes the file's name, its bytes or a parser
diagnostic, and nor does any log line.

| Status | Code | When |
|---|---|---|
| 400 | `DOCUMENT_EMPTY`, `DOCUMENT_TYPE`, `DOCUMENT_TOO_LARGE`, `DOCUMENT_CONTENT` | checked before anything is stored: PDF, JPEG, PNG, TIFF or DOCX only (`UploadPolicy`, then `UploadContentPolicy.verify`), at most 7 MB (7,340,032 bytes) |
| 400 | `DOCUMENT_TOO_LARGE` | a multipart body over the servlet's limit, refused before the handler (`DomainErrorHandler`) |
| 400 | on `Idempotency-Key` | the header missing, or not a UUID |
| 404 | | on `DELETE`, a `documentId` that is not a UUID or that this draft never held (one it held and removed is 204) |
| 429 | | the pod's in-flight upload permit is taken, with `Retry-After: 5`, in every `RATE_LIMIT_MODE` |
| 409 | `DOCUMENT_LIMIT_FIELD`, `DOCUMENT_LIMIT_DRAFT` | 10 files per field, 20 per draft |
| 409 | `DOCUMENT_LIMIT_DRAFT` | more than 140 MB on one draft (`DOCUMENT_STAGING_DRAFT_MAX_BYTES`) |
| 409 | `DOCUMENT_LIMIT_CITIZEN` | more than 210 MB across all of one citizen's drafts (`DOCUMENT_STAGING_CITIZEN_MAX_BYTES`) |
| 409 | `DOCUMENT_CAPACITY` | more than 2 GiB across every citizen together (`DOCUMENT_STAGING_DRAFT_MAX_TOTAL_BYTES`) |
| 409 | `OPERATION_REUSED` | see above |
| 503 | `DOCUMENT_UPLOAD_UNAVAILABLE` | owned staging is switched off (`DOCUMENT_STAGING_ENABLED`, false by default) |

All the limits are checked under the quota lock, so two uploads racing each other cannot both get past one. Draft
payloads never count against `DOCUMENT_STAGING_MAX_TOTAL_BYTES`, so citizens can never stop a deed from being prepared.
A setting below 1, or a citizen limit above the all-citizens total, fails start-up while staging is on.

`POST /citizen/applications` refuses a fourth open draft with 409 `TOO_MANY_DRAFTS`. Submitted applications don't
count. This applies whether staging is on or off.

### Expiry follows the draft

A file's `expiresOn` is fixed at admission as its draft's 90-day cap (the draft's creation plus 90 days), so a file
never outlives its draft. Deleting a draft, or expiring it, discards every `Staged` file in the same transaction.
Nothing moves `expiresOn`. Under ADR-0008 this retention needs the product retention owner's sign-off before prod.
**That sign-off is still open** and is tracked outside this repo.

## Submit queues the files

The evidence rule is in `CitizenApplicationCheck`, which payment start and submit share. Every accepted branch needs
at least one supporting document. The adult on-behalf branch of `/ajyourself` also needs a consent letter
(`consentlettertolodgeonbehalfofanadult_multiupload_1`). A minor aged 16 or 17 on the day received (the case's
`ageOfMinor`) also needs the minor's consent letter (`minorsconsentletter_multiupload_1`), and a minor is never asked
for the adult one. Evidence for a request to the court (`courtconsiderationdocuments_multiupload_1`) is never
required, whatever was ticked. A missing file is a 400 on its field. A file held under a field the route does not need
is not refused, and is queued with the rest: that includes court-consideration evidence beside "No, there is nothing
else" (web drops those files when the citizen changes the answer). Submit asks the rule again under its draft lock. Then, in the transaction that creates the
case, it moves every `Staged` file to `Queued` and binds each to the case and its document type. It writes one
`Waiting` row per file to `deedpoll_citizen_evidence` (V66) and records `CITIZEN_EVIDENCE_QUEUED`, with
`fileCount` only. If that transaction fails, nothing is queued. A replayed submit queues nothing new. A `Queued` file
never expires.

## The attachment job

`domain/citizen/CitizenEvidenceAttachment` runs on a timer on every pod, and the bean exists only while staging is on.
Its settings are under `deedpoll.citizen.evidence`:

| Setting | Default | Meaning |
|---|---|---|
| `CITIZEN_EVIDENCE_ATTACH_INTERVAL` / `_INITIAL_DELAY` | `PT1M` / `PT1M` | the timer |
| `CITIZEN_EVIDENCE_ATTACH_BATCH` | 25 | rows per run at most |
| `CITIZEN_EVIDENCE_RETRY_AFTER` | `PT1M` | the back-off step: the next try waits this times the attempts so far |
| `CITIZEN_EVIDENCE_MAX_RETRY_AFTER` | `PT1H` | the back-off cap |
| `CITIZEN_EVIDENCE_MAX_ATTEMPTS` | 15 | the attempt that makes a row `NeedsAttention` |
| `CITIZEN_EVIDENCE_LEASE` | `PT10M` | a claim's lease, long enough for one file's upload, attach and read-back |

With these defaults, 15 attempts take about **1 hour 45 minutes**, not the 8.5 hours the plan's decision 8 gave.
That figure is CCD linking's, which waits `PT5M` per attempt. Setting `CITIZEN_EVIDENCE_RETRY_AFTER=PT5M` gives 8.5
hours, so files would keep waiting through a working day's outage rather than needing a person. Choose this before
staging is switched on.

The job shares the scheduling pool and refuses to run inside a caller's transaction. It never throws: a failure is one
WARN naming the exception class only. It claims one row at a time (`FOR UPDATE SKIP LOCKED`, with a lease): a
`Waiting` row that is due, or an `Attaching` row whose lease has expired. It only claims rows on a live case that is
linked to CCD, so **an unlinked case's files wait without spending an attempt**. For each row it promotes the stage
(`Queued` to `Promoting`, with an `UploadPending` document row and `DOCUMENT_UPLOADED` recorded under
`AuditActor.citizen`). It then sends and attaches the file through `CdamDocumentUploads` and reads the bytes back.
It decides the outcome by **reading the document row afterwards**, never from the exception:

| Document row afterwards | Outcome |
|---|---|
| `Attached`, read back as the citizen's bytes | stage `Consumed` (payload deleted), row `Attached` |
| `Uploaded` or `AttachUncertain` | temporary: the next attempt resubmits the attach event alone (`CdamDocumentUploads.attachQueued`), never the file |
| `UploadPending` with no upload sent, or a read-back that could not be read | temporary |
| `Failed` | `NeedsAttention` `STORAGE_FAILED` at once |
| `UploadUncertain` (after its two sends), or `UploadPending` with a send counted (a worker died mid-send) | `NeedsAttention` `UPLOAD_UNCERTAIN` at once; **never a third send** |
| `Attached` but the bytes read back differently | `NeedsAttention` `READ_BACK_MISMATCH`, bytes kept |
| a stage or document row in a state the job does not resolve, a queued stage that is not a draft's or whose document type is missing, or a document row that moved on or went before read-back | `NeedsAttention` `UNEXPECTED_STATE` |
| temporary outcomes on every attempt up to `CITIZEN_EVIDENCE_MAX_ATTEMPTS` | `NeedsAttention` `ATTEMPTS_EXHAUSTED` |

On this path, an attach event that never reached CCD (a start-event or token outage) leaves the document row
`Uploaded` rather than `Failed`, so it is retried. **A run stops at its first temporary outcome**, as the CCD linking
sweep does, so an outage of CCD, CDAM or the document store costs one file per run.

### Alerting

Each move into `NeedsAttention` writes one WARN after commit. **This is the line to alert on**:

```
Citizen evidence <queue row id> needs attention: <OUTCOME>
```

It names the queue row's id and the outcome code only, never a uid, file name, token, byte or response body. Each
affected case also gets one note for the rows not yet noted: "N files the applicant uploaded could not be attached to
this case automatically. They are kept and can be retried." The note and the rows' `noted_at` stamp commit together,
and every run writes the notes still owed, so a restart or a failed note between the state change and the note only
delays it. Nothing goes back to the citizen, who has already paid and has a
reference.

Monitoring query:

```sql
SELECT state, outcome, count(*) FROM deedpoll_citizen_evidence GROUP BY state, outcome;
```

## Staff retry

`POST /caseworker/citizen-evidence/{id}/retry` needs `REPAIR_CCD` (a Team leader or Delivery Manager), takes no body,
and is audited as `CITIZEN_EVIDENCE_RETRIED` (`fromState`, `toState`, `outcome`; never a file name). It moves a
`NeedsAttention` row back to `Waiting`, resetting its attempts and clearing its outcome, **only** when:

- its document row is `Uploaded` or `AttachUncertain`, so only the attach event is sent again; or
- its stage is still `Queued`, because it was never promoted; or
- its document row is `UploadPending` with no upload counted (`storageUploadAttempts` 0): it was promoted, but a
  failure before the upload claim (a database error, say) used up its tries, and nothing can have reached CDAM.
- its document row is `Attached`, its stage `Promoting` and its outcome `ATTEMPTS_EXHAUSTED`: the file is on the case
  but its read-back kept failing, so the job reads it back again and sends nothing (a `READ_BACK_MISMATCH` stays
  refused).

The single conditional statement repeats those conditions, so a stale read cannot get past them, and two members of
staff retrying at once make only one move. The answer is 200 `{id, caseId, state, attempts, outcome}`. Anything else
is a 409:

- `NOT_NEEDING_ATTENTION`: the row is waiting, being attached or already attached.
- `NEEDS_INVESTIGATION`: the upload was refused, may have reached CDAM already, or stored different bytes. Investigate
  it as `docs/CDAM-RECOVERY.md` describes. The bytes are kept.

An unknown id, or one on a case that is being deleted, is a 404. Admin's screen for this operation is later work.

## Deletion

Application deletion refuses with 409 `CITIZEN_EVIDENCE_UNRESOLVED` while the case has a draft stage that is `Queued`
or `Promoting`, or a queue row that is not `Attached`. The refusal does not name a file. Staff document deletion
already refuses a `Promoting` stage's document (`DOCUMENT_IN_USE`). A queue row goes with its case and its stage
(`ON DELETE CASCADE`). A deleted draft's payment rows stay, as before.

## Rate limits

Uploads and deletes use the `citizen-document-write` bucket (60 per 10 minutes per `uid`), and the list uses
`citizen-draft-read`. All three routes are in `RateLimitBucket`, under `RATE_LIMIT_MODE`. An upload also takes the
pod's in-flight upload permit (`config/UploadsInFlight`, shared with the staff chain, always enforced). Nothing ahead
of the rate filter reads the multipart body. See `docs/RATE-LIMITS.md`.

## Switching it on

The chart keeps `DOCUMENT_STAGING_ENABLED` false. Steve switches it on in AAT with a flux change after this merges;
that change is not made in this repo. Until then the three routes answer 503, and because the evidence rule is
unconditional, no citizen can pay or submit an application whose route needs a file. **Demo cannot enable it**:
`OwnedStaging` requires CDAM, and demo uses the filesystem store.
