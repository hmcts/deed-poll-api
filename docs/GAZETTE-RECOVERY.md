# Gazette delivery and recovery

A batch sends one email with up to three plain spreadsheet download links, one per non-empty
group, in this order: Adult (adults not referred), Adult referred, and Minor (every minor,
referred or not, with nothing in the sheet saying which). Batches sent before 2026-12-15 had
four sheets (adults referred, adults not referred, minors referred, minors not referred) and
are resent exactly as sent; see [Three sheets and four](#three-sheets-and-four).
`Sent` means Notify accepted the email, not that LG received or published it. The
batch UUID is the Notify reference and the identifier to use for investigation.

The adult workbook has 26 columns and the minor 20. The applicant's email address is in neither (ADR-0014);
batches sent before that change hold files with an Applicant Email column, and their stored bytes are unchanged.

## Configuration and activation

`GAZETTE_ENABLED` defaults to false. If an environment previously enabled it only
for previews, turn it off before deploying this slice: it now also permits new sends.
Preview and new admission need it plus:

- The recipient saved through the admin Gazette setting (with its current revision).
- `NOTIFY_API_KEY` and the existing Notify API URL configuration.
- `NOTIFY_TEMPLATE_GAZETTE`: the three-sheet template every new batch uses. Each request checks and freezes it.
- `NOTIFY_TEMPLATE_GAZETTE_FOUR_SHEETS`: the four-sheet template, read only to resend a batch sent with
  four sheets. Unset or invalid, only such a resend is refused (503 `GAZETTE_UNAVAILABLE`); new batches
  still preview and send.
- The existing `NOTIFY_EMAIL_REPLY_TO_ID` and `NOTIFY_DOCUMENT_RETENTION_WEEKS`
  (1–78 weeks). Download email confirmation is always true.

The three-sheet template's placeholders are exactly `case_count`, `adult_not_referred_spreadsheet`,
`adult_referred_spreadsheet` and `minors_spreadsheet` (file `gazette-minors.xlsx`, stored kind `minors`).
The four-sheet template's are exactly `case_count`, `adult_referred_spreadsheet`,
`adult_not_referred_spreadsheet`, `minor_referred_spreadsheet` and `minor_not_referred_spreadsheet`.
Neither has a `password` placeholder. A group with cases is a download link;
a group with none is the text `None in this batch` and has no file. A case is referred
when the latest directed referral was Approved (a migrated case with no directed referral
follows its own `masterDecision`). The files are plain `.xlsx`: no encryption and no
password anywhere. GOV.UK Notify refuses an open-password workbook (`400 Unsupported file type
'application/encrypted'`), and the business accepted that Notify's download link, its email-confirmation step
and its expiry are protection enough (ADR-0014 in deed-poll-documentation). Never send anything but `.xlsx`.
`file_password` (V60) stays as an unused nullable column and V61 drops its check; batches
refused on AAT while files were encrypted are not `Sent` and are never resent.
Resend of a batch sent before four groups (legacy `adult`/`minor` files) is refused `FILES_UNAVAILABLE`. The initial subject is “Enrolled deed polls for
publication in The London Gazette”; copy remains editable in Notify. The wording
draft is `deed-poll-documentation/plans/active/gazette-email-wording.md`. The court
reply-to mailbox is `kbdeedspoll@justice.gov.uk`; it is not the LG recipient default.

### Template configuration

Steve creates the three-sheet template in the prod and the non-prod Notify services, probes each
with Notify's `/preview` using `None in this batch` for a missing group, and puts its ids in the
chart's `NOTIFY_TEMPLATE_GAZETTE` before the change merges (merging deploys prod, where Gazette is
on). Suggested lines: "Adults: ((adult_not_referred_spreadsheet))", "Adults – referred:
((adult_referred_spreadsheet))", "Minors: ((minors_spreadsheet))"; subject and reply-to as the
four-sheet template's. The four-sheet template stays in Notify unchanged under
`NOTIFY_TEMPLATE_GAZETTE_FOUR_SHEETS`, and is never deleted while a four-sheet batch's files are
held (`GAZETTE_FILE_RETENTION_DAYS` after its send). The shared 26-week download retention is an
AAT test value, not an agreed production retention policy.

### Activation checks

Before enabling delivery, record the provisioned identifiers, retention decision,
monitored support team/escalation contact, evidence-access/retention policy and
external review. Validate all three groups using synthetic cases and a controlled
test recipient, including every download link, opening each file with no password and recipient email confirmation.
Confirm that deployment egress permits direct HTTPS to Notify and cannot replay
POSTs. No explicit/ambient JVM HTTP proxy is used by the Gazette transport. Local
WireMock evidence does not prove deployed egress behaviour or provision templates.

Disable new sends with `GAZETTE_ENABLED=false`. Existing requests remain readable;
identical submissions still return their status. Recovery continues independently.
Changing recipient or template configuration cannot redirect an admitted request:
recipient, template ID, reply-to ID and retention are frozen at admission.

## Read the state before acting

| State | Meaning | Action |
|---|---|---|
| Preparing | Admitted; no send authority recorded | Wait/check the same request. After lease expiry recovery marks NotSent. |
| Sending | Send authority committed; email may have been accepted | Wait/check status. Never create a replacement request. |
| Sent | Provider acceptance and local case/history/notes committed | Delivery/publication are not established. If the links expired, resend while the files are held (see Resending a Sent batch). |
| NotSent | Preparation failed, pre-send lease expired, or explicit 400/403/429 refusal committed | Correct the cause, then start a fresh preview/confirmation with a new key. The original key remains terminal. |
| Uncertain | Acceptance cannot be safely settled or excluded | Investigate; case reservations remain held. No automatic resend or repair endpoint exists; the manual resend applies to `Sent` batches only. |

The owner lease is five minutes. Every minute the recovery scanner selects at most
25 expired Preparing/Sending rows, oldest lease then batch UUID, and settles each
in its own transaction. It never generates files or calls Notify. Multiple replicas
recheck under the request row lock, so only one writes the terminal state/failure
notes. A failed transaction leaves its row eligible for a later pass. A sufficiently
large backlog can take multiple passes; these reads/notes are not a monitored alert.

An expired Sending request becomes Uncertain even if the process died before making
its HTTP call. This conservative outcome is deliberate. A late accepted receipt can
be retained while Uncertain; it cannot automatically release reservations or change
the request to Sent. Expiry alone does not stop the original process.

## Investigating uncertainty

1. Use the Delivery Manager-only request list/detail and complete membership endpoints to
   capture batch ID, state, submission time, frozen recipient and references.
   After a lost HTTP response, repeat the original key **and exact body**, or read
   the known batch ID. A 200 response is terminal, not necessarily successful.
2. An authorised support operator correlates the batch UUID and any provider ID
   with Notify records. Missing provider search results do not prove non-acceptance.
   The API does not expose provider IDs; authorised evidence access is an operational
   prerequisite. If a receipt could not be persisted, the correlation log contains
   only batch UUID, provider UUID and template version, without email content.
3. Preserve the investigation reference and findings. Do not reset state, send-start,
   owner, request key or reservations with SQL. No scheduled resend is supplied; a `Sent` batch can be resent by `POST /caseworker/gazette-notices/{batchId}/resends`.
   Proven acceptance may justify separately reviewed local reconciliation without
   sending; proven non-acceptance may justify separately reviewed reservation release.
   Fence/quiesce the original worker before either action.
4. Until that recovery is approved and performed, keep the request stopped. Never
   include applicant details, spreadsheets, Notify file values or keys in logs/tickets.

The ledger stores file names, counts, byte sizes and SHA-256 with the workbook bytes
(see the next section), not full field snapshots. Frozen references support audit, not
historical regeneration. There is no file export or automatic provider-lookup facility.

## Stored files and their period

When a batch commits Sending, `GazetteRequestLedger.startSend` writes each prepared
workbook's bytes in the same transaction (`deedpoll_gazette_request_file_content`, one row per
batch and kind, checksum held equal to the file evidence's SHA-256). A batch that cannot
store its files never sends; a NotSent or Preparing batch holds none. Each row expires
`GAZETTE_FILE_RETENTION_DAYS` (default 90, 1 to 365, otherwise start-up fails) after the
batch was sent. A resend never moves `expires_at`.

A bounded sweep deletes expired rows (`FOR UPDATE SKIP LOCKED`): on by default, off only
with `GAZETTE_FILE_EXPIRY_ENABLED=false`, `GAZETTE_FILE_EXPIRY_BATCH_SIZE` (50) and
`GAZETTE_FILE_EXPIRY_INTERVAL` (`PT1H`). It runs whether or not `GAZETTE_ENABLED` is
true and logs counts only. Reads refuse an expired row whether or not the sweep has
reached it. Batches sent before this change have no stored files.

## Resending a Sent batch

`POST /caseworker/gazette-notices/{batchId}/resends` (Team leader or Delivery Manager,
`ACCESS_GAZETTE`) with `recipientRevision` and an `Idempotency-Key` sends a new email with
fresh download links to the same stored files, to the Gazette recipient currently saved.
`GET …/resends` lists a batch's resends and `GET …/resends/{resendId}` reads one.
`GET …/resend-recipient` (the same two roles) answers the saved `recipientEmail` (null when none) and the
`recipientRevision` to send back, because the settings read is Delivery Manager only; it reads without a lock and
does not depend on the batch's state.

Refusals (all 409 unless stated): `BATCH_NOT_SENT` (only Sent is resendable; NotSent starts
again with a fresh review, Uncertain is investigated first), `FILES_UNAVAILABLE` (expired,
deleted, or sent before the files were stored), `RESEND_IN_PROGRESS` (one live resend per
batch), `RECIPIENT_CHANGED` (the saved recipient's revision differs from the one the caller
saw), `REQUEST_KEY_REUSED` (same key, different content). 503 `GAZETTE_UNAVAILABLE` when
Gazette is not enabled or provisioned. The same key with the same content answers the
existing resend's status and sends nothing.

A resend is its own record (`deedpoll_gazette_resend`). Its recipient, revision, template
id, reply-to id and retention are frozen at its admission from the current settings, with
the template chosen by the batch's stored file kinds, never by the caller. It never writes the batch's
own row, its reservations, the V31 history or any case's date notice sent.

| Resend state | Meaning | Action |
|---|---|---|
| Preparing | Admitted; no send authority | Wait. After lease expiry recovery marks it Uncertain. |
| Sending | Send authority committed; the email may have been accepted | Wait. Never retried automatically. |
| Sent | Notify accepted the email; one note on each case | None. |
| NotSent | Explicit 400/403/429 refusal committed | Correct the cause and resend with a new key. |
| Uncertain | Outcome cannot be settled | Investigate as above before any further resend. |

Only 400, 403 and 429 prove a refusal; anything else, and any expired lease, settles
Uncertain and is never retried. `GazetteRecovery` settles expired resends too and never
calls a sender. Each resend is audited as `GAZETTE_NOTICE_RESENT` and noted on every case.

### Three sheets and four

A batch's stored kinds decide its layout (`GazetteLayout.of`). Every kind a three-sheet one
(`adult-not-referred`, `adult-referred`, `minors`) is resent under `NOTIFY_TEMPLATE_GAZETTE`;
every kind a four-sheet one (`adult-referred`, `adult-not-referred`, `minor-referred`,
`minor-not-referred`) is resent under `NOTIFY_TEMPLATE_GAZETTE_FOUR_SHEETS`, its stored files
unchanged and never regrouped. A batch holding only adult files reads as three-sheet: both
templates label adult files alike, and its Minor line reads `None in this batch`, which is
true. Legacy `adult`/`minor` batches and any mix of layouts are refused `FILES_UNAVAILABLE`
before configuration is read.

Rollout cautions:

- During a rolling deploy an old pod may admit a four-sheet batch; it is resendable afterwards.
  An old pod cannot resend a three-sheet batch (it does not know `minors` and refuses
  `FILES_UNAVAILABLE`), so do not send or resend a batch while the rollout is in progress.
- V68 is additive and an old binary starts on it, but once a three-sheet batch exists a
  rollback leaves that batch unresendable. Before the first three-sheet batch, rollback is free.
- After the templates exist, in AAT: send one real batch holding all three groups to a real
  mailbox and check the three links download and open, with a referred minor and a minor not
  referred both in the Minor file; and resend a four-sheet batch sent before the change and
  check it arrives with four links under the old wording.

An expired link while the files are still held is therefore a resend. After the files
are deleted, the only route is outside the service.
