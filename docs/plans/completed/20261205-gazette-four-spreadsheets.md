# Plan: four password-protected Gazette spreadsheets (adult/minor x referred/not referred) — API

## Overview

Status: superseded in part by docs/plans/20261207-gazette-plain-spreadsheets.md (files are now plain, no password). Implemented on plan/gazette-four-spreadsheets (api only; admin and its UI do not change); awaiting the Notify template and chart ids and the AAT check.

The London Gazette applies different checks to what it publishes depending on whether the person is a minor or an adult
and whether the case was referred to a judge. The business therefore wants **four** spreadsheets in each Gazette email,
each **password protected**: *Minors Referred*, *Minors Not Referred*, *Adults Referred*, *Adults Not Referred*. Every
spreadsheet keeps today's format (the adult file's 27 columns, the minor file's 21, the same templates); only which
cases it holds changes. The admin UI and the caseworker's process do not change.

Decisions (Steve, 2026-12-05). **Implement them; do not revisit.**

1. **Referred means a judge made a direction that was not a rejection, and the most recent direction decides.** Follow
   the precedent in `domain/referrals/PublicationDirection` (its "latest directed live referral"): a referral is
   *directed* when it is `Decided` or `Closed` and carries a `decision`; the **latest** one is the one with the greatest
   `decisionDate`, ties broken by the greatest referral id, a directed referral with no date being older than any dated
   one. The case is *referred* when that latest directed referral's `decision` is `Approved`. Open, Claimed and
   Withdrawn referrals, and a direction the judge withdrew (back to Claimed with its direction columns cleared), are not
   directed and never count; `dateReferred` alone never counts. **Only when the case has no directed referral at all**
   (a migrated case: V7 left its referral Closed with a NULL `decision`) does the case's own legacy `masterDecision`
   decide, `Approved` meaning referred. The decision table, to be pinned by tests:

   | The case's directed referrals (latest last) | Legacy `masterDecision` | Referred? |
   |---|---|---|
   | none | none or Rejected | no |
   | none | Approved | yes |
   | Approved | any | yes |
   | Rejected | any | no |
   | Approved, then Rejected | any | no (the latest decides) |
   | Rejected, then Approved | any | yes |
   | Approved, then a later one withdrawn or still open | any | yes (the open/withdrawn one is not directed) |
   | Approved, same date, Rejected with the greater id | any | no (the tie-break) |

   This differs from "ever approved" deliberately: a rejection after an approval is the judge's latest word.
2. **One email per batch, as today, with the links embedded: four links in the template where today there are two.**
   The email carries **up to four spreadsheets: one per non-empty group**, as today's email carries one per non-empty
   adult/minor group. A group with no cases gets **no file** (no header-only workbook: the Gazette would receive an empty
   file and the positive case-count checks in the file tables stay as they are) and its line in the email reads
   `None in this batch`.
3. **The password goes in the same email, as today** (the business and the Gazette are still deciding something better,
   which is a later change). It is **random per batch**: one password for all of a batch's files, generated at
   preparation, stored with the files, and included in the email as a new `password` placeholder.
4. **One Notify template replaces the three** (adult, minor, mixed). Steve creates it in Notify; its exact placeholders
   are below. A group with no cases is supplied to the template as plain text, not a link.
5. **The UI contract is unchanged.** `adultCount` and `minorCount` stay on the preview and status responses as totals
   (adult = adult referred + adult not referred). No OpenAPI change except what a test proves is unavoidable.

## Context

Planning baseline: api `origin/master` `0e7ee88b`, whose latest migration is V59. **Take the next free V-number at
execution**: `git fetch`, list `src/main/resources/db/migration`, never reserve one, and never edit a migration once its
PR preview has run (previews migrate AAT's database). Gazette is off in prod (`GAZETTE_ENABLED=false`) and no prod batch
has been sent, so the only history rows are AAT/preview data.

Read `CLAUDE.md` in full first, especially its Gazette sections ("Gazette request evidence (V34)", the frozen-inputs and
resend paragraphs, the file-retention paragraph) and "Never write a failure signal in prose" style notes below.

Read these before designing each task (all under `src/main/java/uk/gov/hmcts/reform/deedpoll/`):

- `domain/gazette/GazetteInput.java` (`from`, the positional `values`, the constructor guard on `kind`),
  `GazetteColumn.java` (`columns(adult)`), `GazetteSpreadsheet.java` (`generate`, `generateInputs`, `workbook`),
  `GeneratedGazetteSpreadsheet.java`, `GazetteFileEvidence.java` (`kind` guard, `of`, `filename`).
- `domain/gazette/GazettePreviews.java` and `GazetteConfirmation.java`: the preview token hashes every `GazetteInput`
  field and value, and admission re-derives the inputs under the case locks and calls `verify`.
- `domain/gazette/GazetteRequestLedger.java`: `admit` (counts, `requests.member(... input.kind())`), `startSend`
  (stores each file's evidence and bytes in the one transaction that commits send authority), `requireFiles`.
- **Every place that assumes two groups** (a review found three the first draft missed): `GazetteResends.admit` (it
  calls `configuration.forGroups(batch.adultCount(), batch.minorCount())` and derives the required held-file count as
  `(adults > 0) + (minors > 0)`, which would refuse a valid four-file batch as `FILES_UNAVAILABLE`),
  `GazettePreviews.preview` (`forGroups(adults, ...)`) and `GazetteFileEvidence` (the `kind` guard). Grep
  `adultCount\|minorCount\|forGroups\|"adult"\|"minor"` over `src/main` and resolve every hit; none may be left deriving
  a file count from the two totals.
- `domain/gazette/GazetteDelivery.java` (`deliver`: generate, `notify.prepare`, `startSend`, send),
  `GazetteResends.java` and `GazetteResendDelivery.java` (a resend re-sends the STORED bytes; `asRequest`).
- `notify/GazetteNotify.java` (`prepare`: filename-to-kind switch, `<kind>_spreadsheet` placeholders, expected-file
  check) and `domain/gazette/GazetteConfiguration.java` (`forGroups` picks one of three templates).
- `repository/GazetteRequestRepository.java` (`member`, `file`, `fileContent`, `storedContent`, `deleteExpiredContent`,
  `lockCase`), `repository/GazetteResendRepository.java` (`storedFiles`, `heldFiles`), `repository/ReferralRepository.java`.
- Migrations V34 (request, request_case, request_file with `kind in ('adult','minor')` and
  `filename = 'gazette-' || kind || '.xlsx'`), V55 (`file_content`: the same kind check, an FK `(batch_id, kind)` to
  `request_file`, and `check (encode(sha256(content), 'hex') = sha256)`), V56 (resend), V7 and V8 (how referrals and
  `decision` are stored), `entity/DeedPoll.java` (`masterDecision`), `entity/enums/MasterDecision.java`.
- Tests: everything under `src/test/java/.../domain/gazette/`, `.../notify/GazetteNotifyTest`,
  `NotifyConfigurationTest`, `.../db/GazetteLedgerUpgradeTest`, and `src/test/resources/gazette/`.

Facts established during planning (re-measure before relying on them):

- **The referral trap.** V7 backfilled each migrated case's referral as `Closed` with `decision` NULL; the judge's
  decision for those cases exists only in the case's `masterDecision` column. Querying the referral table alone would
  put every migrated, approved case in the *not referred* files. A case with `masterDecision = Rejected` is not referred.
- `startSend` already writes file bytes in the same transaction that commits send authority. Encryption makes the bytes
  non-deterministic (random salt), so **the stored SHA-256, the evidence and the `file_content` check are of the
  ENCRYPTED bytes**. Nothing may re-encrypt after the hash is taken.
- A resend (ADR-0013) re-sends stored bytes with fresh links. Its email must carry the password that opens the stored
  file, so the password is frozen with the files and read back on resend. It is never re-read from configuration and
  never regenerated.
- Notify keeps an email's personalisation (including the password) for a few days, as it does for the links today. Do
  not log the password or put it in an exception message, a `toString`, the audit trail or a case note.

## Design

**Groups.** Introduce `GazetteGroup` (in `domain/gazette`): the cross product of layout (`adult`, `minor`) and referral
(`referred`, `notReferred`). It carries: the stored **key** (`adult-referred`, `adult-not-referred`, `minor-referred`,
`minor-not-referred`), the filename (`gazette-<key>.xlsx`), the Notify placeholder (`adult_referred_spreadsheet`,
`adult_not_referred_spreadsheet`, `minor_referred_spreadsheet`, `minor_not_referred_spreadsheet`), and whether it uses the
adult layout. `GazetteInput` keeps `kind` (`adult`|`minor`, which picks the column layout) and gains `referred`; a
`group()` derives the group. Legacy stored kinds `adult` and `minor` (sheets sent before this change) stay valid in the
database and in `GazetteFileEvidence`; they are not new groups.

**Referred, frozen at admission.** `GazetteInput.from(row, referred)`. The referral lookup is one repository query
(`GazetteRequestRepository`, JDBC like its neighbours) over a set of case ids that implements Decision 1's rule and its
table exactly, ordering the directed referrals as `PublicationDirection` does (add a test that the two agree on the
same fixtures, since they answer related questions and must not drift). Preview reads it in its snapshot; admission
reads it **under the case locks** it already takes, with a plain read, **never `FOR UPDATE`**: a referral write takes
the referral lock first and the case lock last, so admission, which already holds a case lock, must not take a referral
lock and invert that order. The value joins the hashed fields in `GazetteConfirmation`, so recording, revising or
withdrawing a direction between preview and confirm is `SELECTION_CHANGED`, not a silent move to another file. A
direction recorded after admission's read simply happened after the batch was frozen. State in "Done as" what you found
about how a direction takes its locks.

**Files.** `GazetteSpreadsheet.generateInputs` groups by `group()` and returns one workbook per non-empty group, using the
existing templates (`adult.xlsx` for the adult groups, `minor.xlsx` for the minor ones), the same header check, the same
cell writing. Order: adult referred, adult not referred, minor referred, minor not referred. Input order survives within
a file. `generate(List<DeedPoll>)` (the entity entry point) must also work; it needs the referral answer, so give it the
same lookup rather than a default of false, or remove it if nothing outside tests calls it (check).

**Password protection.** A small component (for example `GazetteWorkbookProtection`) encrypts a finished `.xlsx` with
Apache POI's Agile encryption (`POIFSFileSystem`, `EncryptionInfo`, `Encryptor`, already on the classpath through
`poi-ooxml`). It generates the batch password with `SecureRandom`: 16 characters from an alphabet without look-alikes
(no `0 O 1 l I`), so a person can type it. `GazetteDelivery.deliver` generates the password once, after
`generateInputs` and before `notify.prepare`, encrypts every file with it, and passes `(files, password)` on.
`GeneratedGazetteSpreadsheet` stays bytes plus name plus count: the password travels beside the files, never in them.

**Storage.** One migration (next free V-number), with no UPDATE of any row (the deletion fence's deferred trigger
refuses an UPDATE of a fenced case, and these tables need none):

- widen `kind` from `varchar(5)` to `varchar(24)` on `deedpoll_gazette_request_case`, `_request_file` and
  `_request_file_content`, and replace each check with `kind in ('adult','minor','adult-referred',
  'adult-not-referred','minor-referred','minor-not-referred')`; the filename check keeps its `'gazette-' || kind ||
  '.xlsx'` form (the longest, `gazette-minor-not-referred.xlsx`, is 31 characters; confirm `filename varchar(40)`);
- add `file_password varchar(64)` (nullable column) to `deedpoll_gazette_request_file_content`, with
  `check (kind in ('adult', 'minor') or file_password is not null)`: **a new-format file can never be stored without its
  password**, and only the two legacy kinds may be passwordless. Every file row of a batch holds the same value.

**The password's contract.**

- *Where:* only `file_password`. *Immutable:* written once by `startSend`'s insert; no statement anywhere updates it.
  *Lifetime:* it is deleted with its row by the existing expiry sweep, exactly as long as the files, and a resend never
  extends either.
- *Mandatory:* `startSend` refuses a null or blank password for any new-format file (the batch goes to `NotSent` with
  `PREPARATION_FAILED`, nothing is sent). A resend whose stored password is missing refuses `FILES_UNAVAILABLE`. **There
  is no fallback to configuration or to generating a new one, ever.**
- *Never exposed:* not in any DTO, OpenAPI schema, audit event, case note, log line, exception message or `toString`.
- *Accepted limitation, to be written into the docs:* the password travels in the same email as the links, so it does not
  protect against someone with access to that mailbox. It protects a spreadsheet once it has been saved or forwarded
  without the email. The Gazette and the business are considering a separate channel; that is a later change.

`GazetteRequestRepository.fileContent` takes the password; add `storedPassword(batch, now)` (empty when no unexpired
row, or NULL). `startSend(claim, files, password)` stores it in the same transaction as the bytes.

`requireFiles` currently compares each file's case count with `adultCount`/`minorCount`. Replace it with a comparison
against the per-group member counts read from `deedpoll_gazette_request_case` (the group is the `kind` column there),
and require exactly one file per non-empty group. `adult_count`/`minor_count` on the request stay as the totals.

**Notify.** One template. `GazetteConfiguration.forGroups(adults, minors)` becomes a no-argument provisioning check that
resolves a single `gazette` template key (`NOTIFY_TEMPLATE_GAZETTE`) and keeps the same refusal when Gazette is disabled
or unprovisioned. `GazetteNotify.prepare(row, files, password, groupCounts)` validates one file per non-empty group with
the right count, then builds the personalisation:

- `case_count`;
- the four `*_spreadsheet` placeholders: a `NotificationClient.prepareUpload` link (confirm-email-before-download and the
  retention period exactly as today) for a group that has a file, and the plain text `None in this batch` for one that
  does not;
- `password`.

`GazetteResendDelivery` reads the stored files and the stored password and calls the same `prepare`; its group counts
come from the batch's `request_case` rows. `GazetteResends.admit` derives the required held-file count from the batch's
**non-empty groups** (the same `request_case` counts), not from the two totals, and takes the template from the single
`gazette` key.

**Legacy batches.** A batch sent before this change has `adult`/`minor` file rows, unencrypted bytes and no password.
The new template shows four group lines and a password, so it would mislabel those files. **Resend of a legacy batch
is refused with `FILES_UNAVAILABLE`, decided in `admit` before any template or configuration is read**, rather than
sent unprotected or under the wrong labels. This is acceptable because Gazette has been off in prod and no prod batch
has been sent; Steve confirms that against the prod database before the deploy (see Rollout). Check that the refusal's
message reads sensibly for this case, and that the status page still shows a legacy batch's history unchanged.

**Notify template (Steve creates it; the plan only names it).** Placeholders, exactly: `case_count`,
`adult_referred_spreadsheet`, `adult_not_referred_spreadsheet`, `minor_referred_spreadsheet`,
`minor_not_referred_spreadsheet`, `password`. Suggested body lines: "Adults – referred: ((adult_referred_spreadsheet))",
"Adults – not referred: ((adult_not_referred_spreadsheet))", "Minors – referred: ((minor_referred_spreadsheet))",
"Minors – not referred: ((minor_not_referred_spreadsheet))", "Password for all four spreadsheets: ((password))". Subject
and reply-to stay as `docs` in deed-poll-documentation describes. Before enabling Gazette anywhere, Steve probes it with
Notify's `/preview` using the text value for a missing group.

## Rollout

- **Order:** merge and deploy the api (the migration is additive, and Gazette is off in prod, so nothing observable
  changes); then Steve creates the Notify template and the chart gets its real ids; only then is Gazette enabled, in AAT
  first. Take the migration's V-number at execution; populate a database with legacy-kind rows and run the upgrade
  against it (`GazetteLedgerUpgradeTest`).
- **Rolling deploy:** the widened checks are accepted by the old binary's inserts of old kinds, but an old pod cannot
  read or resend a batch with a new kind. Nothing is sent while Gazette is off; in AAT, do not send a batch across the
  rollout.
- **Rollback boundary:** once any new-format batch exists, rolling the binary back strands that batch (an old pod cannot
  resend it). Before Gazette is enabled in an environment, rollback is free.
- **Verification a unit test cannot give** (Steve, in AAT, after the template exists): send one real batch containing all
  four groups to a real mailbox; check Notify accepted the encrypted bytes, the four links download, each file opens in
  Excel with the emailed password and not without it, and the Gazette's own software can open one. Also check a resend.
  `src/main/resources/gazette-templates/README.md` already records that an Excel visual check of the sheets is
  outstanding; this closes it for the encrypted form.

## Acceptance criteria

Every one of these is a named test or a recorded manual check:

- Every selected case lands in exactly one group, the group is the correct one for its type and referral answer, and the
  aggregate adult and minor totals equal what they were before the change for the same selection.
- Recording, revising or withdrawing a relevant direction between preview and admission is `SELECTION_CHANGED`.
  Admission takes no referral lock (the referral-first, case-last order is untouched).
- Decrypting a file with the emailed password preserves its headers, cell types, dates and the per-case withholding
  (above all the transgender-minor names); a missing or wrong password does not open it.
- A resend carries the stored ciphertext (identical bytes and SHA-256) and the original password, whatever has since
  changed in configuration, the cases or the referrals; the existing checksum assertions in `GazetteResendDeliveryTest`
  stay and are extended to four groups.
- If any file or the password cannot be stored, nothing is sent and the batch is released; expiry removes the content and
  the password together; a resend never extends retention.
- A controlled Notify test (the repository's fake Notify server) downloads each file from the link in the email request
  and decrypts it with the `password` value in the same request.

**Out of scope:** admin changes; a separate password email; any change to what a case publishes (the per-case
publication rule and its blanking stay as master has them); Notify provisioning; flux.

## Constraints

- Run Gradle in the **foreground** with a 600000 ms timeout, never in the background. Before starting a build, check
  `pgrep -f 'gradlew|GradleWorkerMain'` and wait if one is running. If a build outlives the cap, stop and record it.
- Never edit `src/test/resources/reference/`. Never edit an existing migration. Never log, print, assert in a failure
  message, or persist anywhere but `file_password` the batch password.
- Keep Javadoc and lines within checkstyle (120 columns; a summary line on every public Javadoc). Comments say why.
- Never write the literal word used as ralphex's failure signal in any prose, even to say something did not occur.

## Validation Commands

Run from this repository root, in the foreground, never two Gradle builds at once. Green after every task.

```bash
export TESTCONTAINERS_RYUK_DISABLED=true JAVA_TOOL_OPTIONS=-XX:UseSVE=0
flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

`checkstyle.sh` must report OK. The final gate forces the tests (`./gradlew test --rerun integration --rerun`, same
environment) and records the counts from the XML, not from Gradle's summary.

## Implementation Steps

### Task 1: The group model and the referred lookup

- [x] Add `GazetteGroup` with its table test (key, filename, placeholder, layout for all four; round trip from the key;
  legacy `adult`/`minor` are not groups). Add `referred` to `GazetteInput` (and its constructor guard and redacted
  `toString`), `group()`, and let `GazetteFileEvidence` accept the four new kinds as well as the two legacy ones, with
  `of(file)` mapping the four new filenames and `filename()` returning the right one for each.
- [x] Add the referral query to `GazetteRequestRepository` and wire it into `GazettePreviews.preview` and
  `GazetteRequestLedger.admit` (under the case locks), calling `GazetteInput.from(row, referred)`. Add `referred` to the
  fields `GazetteConfirmation.issue` hashes.
- [x] Tests, through the real repository against Postgres: **every row of Decision 1's table**; plus Approved in
  Decided and in Closed; Open, Claimed and Withdrawn alone are not referred; a withdrawn direction (back to Claimed,
  columns cleared) does not count; a migrated case (Closed, NULL `decision`) follows its `masterDecision`; `dateReferred`
  alone is not referred; this query and `PublicationDirection` order the same fixtures identically. And: recording,
  revising and withdrawing a direction between preview and admission each make admission refuse `SELECTION_CHANGED`,
  and a property-style test that every selected case lands in exactly one group.

Done as: `GazetteGroup` (enum, declaration order = file order); `GazetteInput.from(row, referred)` with `group()`;
`GazetteFileEvidence` accepts the four new kinds plus the legacy two. `GazetteRequestRepository.referred(rows)` runs one
`DISTINCT ON` query over the referral table (Decided/Closed with a decision, latest by decisionDate DESC NULLS LAST then
id DESC) and falls back to each row's own `masterDecision` only for a case with no directed referral. It is a plain
read with no lock: a direction takes the referral lock first and the case lock last, and admission already holds the
case lock. `referred` is hashed in `GazetteConfirmation`. Stored kinds on `request_case` stay `adult`/`minor` until
Task 3's migration. `GazetteSpreadsheet.generate(List<DeedPoll>)` passes false for now; Task 2 resolves it.
Tests: `GazetteReferredTest` (table, states, withdrawn, migrated, dateReferred, SELECTION_CHANGED for record, revise and
withdraw, exactly-one-group) and `GazetteReferredAgreementTest` (agrees with `PublicationDirection`).

### Task 2: Four workbooks, encrypted

- [x] Change `GazetteSpreadsheet.generateInputs` to one workbook per non-empty group in the stated order, named by the
  group. Resolve `generate(List<DeedPoll>)` as the Design says. Update `GazetteSpreadsheetTest` and
  `GazetteCustomisedSheetTest` (which checks mapped inputs, not workbook bytes, so it needs only the new `referred`
  argument and no decryption): every group alone and all four together; an empty group produces no file; input order
  within a file; each file's header and cells are exactly what the old adult/minor file held for the same cases.
- [x] Add the protection component and its tests: a file encrypted with the generated password opens with that password
  (via `WorkbookFactory.create(stream, password)`) and its cells equal the unencrypted workbook's; it does not open with
  another password or none; two encryptions of the same input differ; the password is 16 characters from the alphabet
  and two calls differ. Check the encrypted size stays far below the 2 MB `byte_size` limit for 100 cases of the widest
  rows and record the figure in "Done as".

Done as: `GazetteSpreadsheet.generateInputs` makes one workbook per non-empty `GazetteGroup` in declaration order, named by
`group.filename()`. `generate(List<DeedPoll>)` is kept for tests only (nothing in production calls it) and now takes the
referral answer as `Set<String> referredIds`, never defaulting it. `GazetteWorkbookProtection` makes the 16-character
password (SecureRandom, no look-alikes) and encrypts a file with POI Agile encryption, dropping the cause from its
exception. Encrypted size for 100 adult cases with 100-character forenames: 16,896 bytes, far below the 2 MB limit.
Tests: `GazetteSpreadsheetTest` (four groups, empty group, order), `GazetteWorkbookProtectionTest`. Known and expected:
`GazetteDeliveryApiTest` fails until Tasks 3 and 4, because the ledger kinds and `GazetteNotify`'s filename switch still
know only `gazette-adult.xlsx` and `gazette-minor.xlsx`.

### Task 3: Storage, the ledger and the lifecycle

- [x] Write the migration as Design describes. Extend `GazetteLedgerUpgradeTest`: legacy rows with kind `adult`/`minor`
  and no password survive the upgrade unchanged and still satisfy the checks; a new kind and a password insert; a new
  kind with a NULL password is refused; an unknown kind is refused; the sha-of-content check still bites on encrypted bytes.
- [x] Update `GazetteRequestRepository` (`member` stores the group key; `fileContent` stores the password;
  `storedPassword`; per-group member counts), `requireFiles`, and `startSend(claim, files, password)`. Update
  `GazetteDelivery.deliver` to generate and apply the password between `generateInputs` and `prepare`. Update
  `GazetteResends.admit` (required held-file count from the batch's non-empty groups, the single template, the early
  legacy refusal) and `GazettePreviews.preview`. Tests: a batch with
  one, two, three and four groups; counts per group enforced; a missing or extra group is refused as today; the stored
  bytes' hash equals the evidence's; the password is stored once per file row and removed with them by
  `GazetteFileExpiry`; `FilesNotStored` still releases the batch with no send.

Done as: V60 widens `kind` to varchar(24) on the three tables, replaces each check with the six allowed kinds (the file
content's FK is dropped and re-added around the type change) and adds `file_password varchar(64)` with the
password-required check for the four new kinds; it updates no row. `GazetteRequestRepository`: `member` stores the group
key (`input.group().key()`), `fileContent` takes the password, new `storedPassword(batch, now)` and `groupCounts(batch)`.
`requireFiles` compares each file with the per-group member counts and requires exactly one file per non-empty group.
`startSend(claim, files, password)` throws `FilesNotStored` for a null or blank password before storing anything, so
`GazetteDelivery` releases the batch with no send. `GazetteDelivery.deliver` makes the password and encrypts each file
between `generateInputs` and `prepare`. `GazetteResends.admit` refuses a batch with any legacy or unknown kind, or no
held password, as `FILES_UNAVAILABLE`, the legacy check coming before configuration is read; the held-file count is the
number of non-empty groups. `GazettePreviews.preview` needed no change (it reads the totals only). The configuration
still resolves its template through `forGroups` and `GazetteNotify` is untouched: both are Task 4's, so
`GazetteDeliveryApiTest` (28) and `GazetteResendDeliveryTest` (8) fail until then. Tests: `GazetteLedgerUpgradeTest`,
`GazetteRequestLedgerTest` (one to four groups, password stored on every row and removed by the expiry delete, missing or
extra group, wrong count, no password), `GazetteResendsTest` (legacy, missing password).

### Task 4: Notify, the single template, send and resend

- [x] `GazetteConfiguration`: one `gazette` template key and no-argument provisioning; update `GazetteConfigurationTest`
  and `NotifyConfigurationTest`. Remove the three old keys from `application.yaml`; add `gazette:
  ${NOTIFY_TEMPLATE_GAZETTE:DEED_POLL_PLACEHOLDER}`.
- [x] `GazetteNotify.prepare` and `GazetteResendDelivery` as Design says. Tests (`GazetteNotifyTest`,
  `GazetteDeliveryApiTest`, `GazetteResendDeliveryTest`, `GazettePreviewApiTest`, `GazetteRequestLedgerTest`): the email
  body sent to the fake Notify carries `password` and exactly the four placeholders, with a link object for present
  groups and `None in this batch` for absent ones; the downloaded bytes decrypt with that password and hold only that
  group's cases; a resend carries the **same** password and the same files; a legacy batch with no password refuses
  `FILES_UNAVAILABLE` on resend; an uncertain or refused send behaves exactly as before; the password appears in no log
  line, exception message, case note or audit entry (assert on captured output for one full send).
- [x] Prove the UI contract: the preview and status responses still carry `adultCount` and `minorCount` as totals across
  the referred and not-referred groups, and the OpenAPI publisher test is green with no schema change.

Done as: `GazetteConfiguration.forBatch()` resolves the single `gazette` template (`NOTIFY_TEMPLATE_GAZETTE`, placeholder
default in `application.yaml`); the three old keys are gone. `GazetteNotify.prepare(row, files, password, groupCounts)`
needs one file per non-empty group with the right count, puts a link object for present groups and `None in this batch`
for absent ones, plus `case_count` and `password`. `GazetteDelivery` passes the per-group counts from the admitted
inputs; `GazetteResendDelivery` passes the stored password and `groupCounts(batch)`. The chart's one variable was set to
the placeholder now (Task 5 covers the rest of the chart). `SdkMigrationOrderTest` now pins V1 to V60. Tests updated:
`GazetteNotifyTest`, `GazetteDeliveryApiTest` (decrypts with the sent password; the password is in no note, audit row or
response), `GazetteResendDeliveryTest`, `GazetteResendsTest`, `GazettePreviewApiTest`, `GazetteConfigurationTest`,
`NotifyConfigurationTest`; `GazetteReferredTest` proves the preview's adultCount/minorCount stay totals across groups.

### Task 5: Chart, docs and the final gate

- [x] `charts/deed-poll-api/values.yaml`: replace the three `NOTIFY_TEMPLATE_GAZETTE_*` entries with one
  `NOTIFY_TEMPLATE_GAZETTE`, set to `DEED_POLL_PLACEHOLDER` in every environment (the real ids are Steve's, added after he
  creates the template; the code already refuses `GAZETTE_UNAVAILABLE` for a placeholder). Do not leave the old three,
  and do not point the new variable at an old template: the old ones lack the new placeholders and Notify would refuse.
- [x] Update `README.md` (the Gazette paragraph naming the three variables), `docs/GAZETTE-RECOVERY.md` (the variable
  table and the file description), and `CLAUDE.md`'s Gazette paragraphs (four groups, the password, one template, the
  resend reads the stored password, the referral rule with the migrated-case trap).
- [x] Final gate: the full validation commands with the forced test rerun, counts recorded from the XML. Write a "Done as"
  note per task with what was actually built and any deviation, and list for Steve: the template to create, the chart ids
  to add, the Notify `/preview` probe, and the documentation repo pages to update (`plans/active/gazette-email-wording.md`,
  `journeys/process-maps/05-london-gazette-publication.md`, ADR-0013's file wording).

Done as: the chart already held the single `NOTIFY_TEMPLATE_GAZETTE` placeholder from Task 4; its stale comment about the
old non-prod templates is replaced. README, docs/GAZETTE-RECOVERY.md (variable, placeholders, password limitation, legacy
resend refusal) and CLAUDE.md (a new bullet on the four groups) are updated. Final gate: unit tests 6093 (1 skipped, 0
failures), integration 32 (0 failures), from the XML after a forced rerun; checkstyle OK; git diff --check clean.

For Steve: create the single Notify template with the six placeholders; add its id to the chart for each environment;
probe it with Notify's /preview using `None in this batch` for a missing group; update the documentation repo pages
`plans/active/gazette-email-wording.md`, `journeys/process-maps/05-london-gazette-publication.md` and ADR-0013's file
wording; run the AAT verification (one four-group batch, decrypt each file, a resend); confirm no prod batch was sent.
