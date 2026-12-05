# Plan: four password-protected Gazette spreadsheets (adult/minor x referred/not referred) — API

## Overview

Status: ready to run (api only; admin and its UI do not change).

The London Gazette applies different checks to what it publishes depending on whether the person is a minor or an adult
and whether the case was referred to a judge. The business therefore wants **four** spreadsheets in each Gazette email,
each **password protected**: *Minors Referred*, *Minors Not Referred*, *Adults Referred*, *Adults Not Referred*. Every
spreadsheet keeps today's format (the adult file's 27 columns, the minor file's 21, the same templates); only which
cases it holds changes. The admin UI and the caseworker's process do not change.

Decisions (Steve, 2026-12-05). **Implement them; do not revisit.**

1. **Referred means a judge made a direction that was not a rejection.** A case is *referred* if it has a referral whose
   `decision` is `Approved`, **or** its own legacy `masterDecision` column is `Approved`. A referral that is Open,
   Claimed, Withdrawn or Rejected does not count, and `dateReferred` alone does not count. Any one qualifying referral is
   enough (a case can hold many over its life).
2. **One email per batch, as today, with the links embedded: four links instead of two.** An empty group gets no file.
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
(`GazetteRequestRepository`, JDBC like its neighbours) over a set of case ids: true when a `deedpoll_referral` row for
the case has `decision = 'Approved'`, or the case's own `masterDecision = 'Approved'`. Preview reads it in its snapshot;
admission reads it **under the case locks** it already takes. The value joins the hashed fields in `GazetteConfirmation`
so a direction recorded between preview and confirm is `SELECTION_CHANGED`, not a silent move to another file. Check how
a direction is recorded: if it does not take the case's row lock, say so in the task's "Done as" note; the fingerprint
check is the guard, and admission's read under the lock is the freeze.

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
- add `file_password varchar(64)` (nullable) to `deedpoll_gazette_request_file_content`. Every file row of a batch holds
  the same value. It is deleted with the row by the existing expiry sweep, so it lives exactly as long as the files.
  Legacy rows keep NULL.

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
come from the batch's `request_case` rows. **A resend of a batch with no stored password** (a legacy row) refuses with
`FILES_UNAVAILABLE` rather than sending an unprotected file; check that code's message reads sensibly for this case.

**Notify template (Steve creates it; the plan only names it).** Placeholders, exactly: `case_count`,
`adult_referred_spreadsheet`, `adult_not_referred_spreadsheet`, `minor_referred_spreadsheet`,
`minor_not_referred_spreadsheet`, `password`. Suggested body lines: "Adults – referred: ((adult_referred_spreadsheet))",
"Adults – not referred: ((adult_not_referred_spreadsheet))", "Minors – referred: ((minor_referred_spreadsheet))",
"Minors – not referred: ((minor_not_referred_spreadsheet))", "Password for all four spreadsheets: ((password))". Subject
and reply-to stay as `docs` in deed-poll-documentation describes. Before enabling Gazette anywhere, Steve probes it with
Notify's `/preview` using the text value for a missing group.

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

- [ ] Add `GazetteGroup` with its table test (key, filename, placeholder, layout for all four; round trip from the key;
  legacy `adult`/`minor` are not groups). Add `referred` to `GazetteInput` (and its constructor guard and redacted
  `toString`), `group()`, and let `GazetteFileEvidence` accept the four new kinds as well as the two legacy ones, with
  `of(file)` mapping the four new filenames and `filename()` returning the right one for each.
- [ ] Add the referral query to `GazetteRequestRepository` and wire it into `GazettePreviews.preview` and
  `GazetteRequestLedger.admit` (under the case locks), calling `GazetteInput.from(row, referred)`. Add `referred` to the
  fields `GazetteConfirmation.issue` hashes.
- [ ] Tests, through the real repository against Postgres: a case with an Approved referral (Decided, then Closed) is
  referred; a Rejected one is not; Open, Claimed and Withdrawn are not; a migrated case with `masterDecision` Approved
  and a Closed referral with NULL `decision` is referred; `masterDecision` Rejected is not; a case with one Rejected and
  one Approved referral is referred; a case with `dateReferred` set and no direction is not. And: recording a direction
  between preview and admission makes admission refuse `SELECTION_CHANGED`.

### Task 2: Four workbooks, encrypted

- [ ] Change `GazetteSpreadsheet.generateInputs` to one workbook per non-empty group in the stated order, named by the
  group. Resolve `generate(List<DeedPoll>)` as the Design says. Update `GazetteSpreadsheetTest` and
  `GazetteCustomisedSheetTest`: every group alone and all four together; an empty group produces no file; input order
  within a file; each file's header and cells are exactly what the old adult/minor file held for the same cases.
- [ ] Add the protection component and its tests: a file encrypted with the generated password opens with that password
  (via `WorkbookFactory.create(stream, password)`) and its cells equal the unencrypted workbook's; it does not open with
  another password or none; two encryptions of the same input differ; the password is 16 characters from the alphabet
  and two calls differ. Check the encrypted size stays far below the 2 MB `byte_size` limit for 100 cases of the widest
  rows and record the figure in "Done as".

### Task 3: Storage, the ledger and the lifecycle

- [ ] Write the migration as Design describes. Extend `GazetteLedgerUpgradeTest`: legacy rows with kind `adult`/`minor`
  and no password survive the upgrade unchanged and still satisfy the checks; a new kind and a password insert; an
  unknown kind is refused; the sha-of-content check still bites on encrypted bytes.
- [ ] Update `GazetteRequestRepository` (`member` stores the group key; `fileContent` stores the password;
  `storedPassword`; per-group member counts), `requireFiles`, and `startSend(claim, files, password)`. Update
  `GazetteDelivery.deliver` to generate and apply the password between `generateInputs` and `prepare`. Tests: a batch with
  one, two, three and four groups; counts per group enforced; a missing or extra group is refused as today; the stored
  bytes' hash equals the evidence's; the password is stored once per file row and removed with them by
  `GazetteFileExpiry`; `FilesNotStored` still releases the batch with no send.

### Task 4: Notify, the single template, send and resend

- [ ] `GazetteConfiguration`: one `gazette` template key and no-argument provisioning; update `GazetteConfigurationTest`
  and `NotifyConfigurationTest`. Remove the three old keys from `application.yaml`; add `gazette:
  ${NOTIFY_TEMPLATE_GAZETTE:DEED_POLL_PLACEHOLDER}`.
- [ ] `GazetteNotify.prepare` and `GazetteResendDelivery` as Design says. Tests (`GazetteNotifyTest`,
  `GazetteDeliveryApiTest`, `GazetteResendDeliveryTest`, `GazettePreviewApiTest`, `GazetteRequestLedgerTest`): the email
  body sent to the fake Notify carries `password` and exactly the four placeholders, with a link object for present
  groups and `None in this batch` for absent ones; the downloaded bytes decrypt with that password and hold only that
  group's cases; a resend carries the **same** password and the same files; a legacy batch with no password refuses
  `FILES_UNAVAILABLE` on resend; an uncertain or refused send behaves exactly as before; the password appears in no log
  line, exception message, case note or audit entry (assert on captured output for one full send).
- [ ] Prove the UI contract: the preview and status responses still carry `adultCount` and `minorCount` as totals across
  the referred and not-referred groups, and the OpenAPI publisher test is green with no schema change.

### Task 5: Chart, docs and the final gate

- [ ] `charts/deed-poll-api/values.yaml`: replace the three `NOTIFY_TEMPLATE_GAZETTE_*` entries with one
  `NOTIFY_TEMPLATE_GAZETTE`, set to `DEED_POLL_PLACEHOLDER` in every environment (the real ids are Steve's, added after he
  creates the template; the code already refuses `GAZETTE_UNAVAILABLE` for a placeholder). Do not leave the old three,
  and do not point the new variable at an old template: the old ones lack the new placeholders and Notify would refuse.
- [ ] Update `README.md` (the Gazette paragraph naming the three variables), `docs/GAZETTE-RECOVERY.md` (the variable
  table and the file description), and `CLAUDE.md`'s Gazette paragraphs (four groups, the password, one template, the
  resend reads the stored password, the referral rule with the migrated-case trap).
- [ ] Final gate: the full validation commands with the forced test rerun, counts recorded from the XML. Write a "Done as"
  note per task with what was actually built and any deviation, and list for Steve: the template to create, the chart ids
  to add, the Notify `/preview` probe, and the documentation repo pages to update (`plans/active/gazette-email-wording.md`,
  `journeys/process-maps/05-london-gazette-publication.md`, ADR-0013's file wording).
