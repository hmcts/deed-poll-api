# Plan: three Gazette spreadsheets (Adult, Adult referred, Minor) — API

Status: implemented 2026-12-15; blocked on Steve's three-sheet Notify template ids (`NOTIFY_TEMPLATE_GAZETTE` in
`charts/deed-poll-api/values.yaml`). Move to `completed/` once they are set and this merges.

## Overview

Business feedback (Steve, 2026-12-15): a Gazette batch sends four spreadsheets today (plan
`docs/plans/completed/20261205-gazette-four-spreadsheets.md`): adult referred, adult not referred, minor referred,
minor not referred. The business wants three: **Adult**, **Adult referred** and **Minor**. The two minor sheets become
one, in the minor layout (20 columns), with nothing in it saying which minors were referred.

Gazette sending has been **on in prod since 2026-12-03** (flux #49540), so real four-sheet batches exist and the Notify
template in use has four link placeholders. This plan changes every new batch to three sheets and keeps every batch
already sent resendable exactly as it was sent.

Admin needs no change: its Gazette screens show only the adult and minor totals (`adultCount`, `minorCount`), which this
plan keeps.

## Decisions (Steve, 2026-12-15) — implement these, do not revisit

1. **Three sheets for every new batch, in this order:** Adult (adults not referred), Adult referred, Minor (every
   minor, referred or not). The order is the order the files are made, stored and listed, and the order of the
   placeholders in the personalisation map.
2. **No marker in the Minor sheet.** Exactly the minor layout's 20 columns as today; no "referred" column, no sort by
   referral. A minor's referral answer still decides nothing about which sheet it goes in.
3. **A batch already sent with four sheets is resent as sent:** its stored four files, under the four-sheet Notify
   template, with the four-sheet placeholders. It is never regrouped. A batch sent before the four-way split (legacy
   `adult`/`minor` files) stays refused `FILES_UNAVAILABLE`, as today.
4. **New key `minors`** for the merged sheet: filename `gazette-minors.xlsx`, placeholder `minors_spreadsheet`. It does
   not reuse the legacy `minor` kind, so a stored kind always says which layout its batch was sent in. The adult keys
   are unchanged (`adult-not-referred`, `adult-referred`), so their filenames and placeholders are the same in both
   layouts.
5. **Two template settings.** `NOTIFY_TEMPLATE_GAZETTE` becomes the **three-sheet** template (new ids, which Steve
   creates in Notify). New `NOTIFY_TEMPLATE_GAZETTE_FOUR_SHEETS` holds today's ids, used only to resend a four-sheet
   batch. Neither is ever chosen by the caller: the batch's stored kinds choose.

## Context

- `domain/gazette/GazetteGroup.java`: the four groups (key, filename, placeholder, adult layout, referred). `of(layout,
  referred)` is called by `GazetteInput.group()`. `fromKey`/`fromFilename` are used by `GazetteFileEvidence`,
  `GazetteResends.admit` and `notify/GazetteNotify`.
- `domain/gazette/GazetteSpreadsheet.generateInputs`: one workbook per non-empty group, in `GazetteGroup.values()`
  order.
- `notify/GazetteNotify.prepare`: checks one file per non-empty group, then puts `case_count` and one placeholder per
  group (a download link, or `NONE` = `None in this batch`). Iterates `GazetteGroup.values()` twice.
- `domain/gazette/GazetteResends.admit`: refuses a batch whose stored kinds include one `GazetteGroup.fromKey` does not
  know (that is how legacy batches are refused today), then takes `configuration.forBatch()`, the **current**
  configuration. `GazetteResendDelivery` sends the stored files with it. So today a resend always uses the current
  template.
- `domain/gazette/GazetteConfiguration`: reads `notify.templateId("gazette")`, validates it as a UUID, builds
  `GazetteDeliveryConfiguration(templateId, replyToId, retentionWeeks)`.
- `domain/gazette/GazetteFileEvidence`: `LEGACY_KINDS = {adult, minor}`; the constructor accepts a legacy kind or a
  `GazetteGroup` key; `of(file)` maps a filename to a kind.
- `application.yaml` line ~238: `templates.gazette: ${NOTIFY_TEMPLATE_GAZETTE:DEED_POLL_PLACEHOLDER}`.
- `charts/deed-poll-api/values.yaml` line ~206: `NOTIFY_TEMPLATE_GAZETTE` is `0d9e83bf-b128-43e7-a800-a7a18b42d3b4` in
  prod and `00596d55-0954-427d-ac95-d049166a1fab` elsewhere. Those are today's four-sheet templates.
- Migration `V60__gazette_four_groups.sql`: the `kind` check on `deedpoll_gazette_request_case`,
  `deedpoll_gazette_request_file` and `deedpoll_gazette_request_file_content` allows the two legacy kinds and the four
  group keys (varchar(24)). V61 dropped the password check.
- `docs/GAZETTE-RECOVERY.md` lists the template's placeholders; `README.md` names the template variable.

## Design

**Layouts.** Add `GazetteLayout` (an enum in `domain/gazette`): `FOUR_SHEETS` and `THREE_SHEETS`. Each knows its groups
in order and its template key (`gazette-four-sheets` for FOUR_SHEETS, `gazette` for THREE_SHEETS). `GazetteGroup`
becomes five values: `ADULT_NOT_REFERRED`, `ADULT_REFERRED`, `MINORS` (THREE_SHEETS, in that order) and
`MINOR_REFERRED`, `MINOR_NOT_REFERRED` (FOUR_SHEETS only, kept so stored four-sheet batches stay readable and
resendable). FOUR_SHEETS' order is today's: adult-referred, adult-not-referred, minor-referred, minor-not-referred.

- `GazetteLayout.of(Set<String> storedKinds)`: THREE_SHEETS if every kind is a THREE_SHEETS key, FOUR_SHEETS if every
  kind is a FOUR_SHEETS key, otherwise empty (legacy, unknown, or a mix). The two adult keys belong to both layouts, so
  a batch holding only adult files is THREE_SHEETS. That is correct: both templates label adult files the same way. A
  four-sheet adult-only batch resent under the three-sheet template shows `None in this batch` for Minor, which is
  true.
- `GazetteInput.group()` always answers a THREE_SHEETS group: adult layout plus referred gives ADULT_REFERRED, adult
  layout not referred gives ADULT_NOT_REFERRED, the minor layout gives MINORS whatever the referral answer.
  `GazetteGroup.of` is replaced or narrowed so nothing new can be made in a FOUR_SHEETS-only group.
- `GazetteSpreadsheet.generateInputs` iterates `GazetteLayout.THREE_SHEETS.groups()`.
- `GazetteNotify.prepare` takes the layout (new admission: THREE_SHEETS; resend: the batch's) and iterates its groups
  for the completeness check and the placeholders. A file whose group is not in the layout is refused ("Unexpected
  Gazette file"), as today.
- `GazetteFileEvidence`: accepts the five group keys plus the legacy kinds. `of(file)` is unchanged in shape.

**Configuration.** `GazetteConfiguration` validates both template ids the same way and can provision for a layout.
`forBatch()` stays the three-sheet configuration for admission and previews. Add `forLayout(GazetteLayout)` for resend.
Four-sheet provisioning fails the same way an invalid three-sheet id does (Gazette not provisioned), but only when a
four-sheet resend asks for it. A missing four-sheet id must never stop a new batch. `application.yaml` adds
`templates.gazette-four-sheets: ${NOTIFY_TEMPLATE_GAZETTE_FOUR_SHEETS:DEED_POLL_PLACEHOLDER}` (match how
`notify.templateId` resolves keys; if a hyphenated key is awkward there, use `gazetteFourSheets` and say so in the
Javadoc).

**Resend.** `GazetteResends.admit` replaces the `fromKey` test with `GazetteLayout.of(groups.keySet())`: empty gives
`FILES_UNAVAILABLE`, before any configuration is read, as today. It then takes `configuration.forLayout(layout)`, so the
frozen configuration on the resend row is that layout's template. `GazetteResendDelivery` passes the layout to
`prepare`. Keep the existing order of the checks in `admit` and its Javadoc.

**Migration (additive, next free V-number at execution; V67 is taken).** Add `minors` to the three `kind` checks
(drop and re-add each, with the six existing values plus `minors`). No UPDATE of any row: the deletion fence's
deferred trigger refuses an UPDATE of a fenced case (see V60's header). `minors` fits varchar(24).

**Chart.** In `charts/deed-poll-api/values.yaml`: `NOTIFY_TEMPLATE_GAZETTE_FOUR_SHEETS` takes today's two ids
unchanged, in the same `{{ if eq .Values.global.environment "prod" }}` form. `NOTIFY_TEMPLATE_GAZETTE` takes the new
three-sheet ids. **Steve supplies them before this merges.** Until he does, leave the current ids in place with a
`TODO(Steve): three-sheet template ids` comment, and state in the PR body that it must not merge until they are
replaced, because merging deploys prod, where Gazette is on. Update `DeploymentChartConformanceTest` if it lists
the chart's Notify variables.

**Notify template (Steve creates it; the plan only names it).** One new template in the prod Notify service and one in
the non-prod service. Placeholders, exactly: `case_count`, `adult_not_referred_spreadsheet`,
`adult_referred_spreadsheet`, `minors_spreadsheet`. Suggested lines: "Adults: ((adult_not_referred_spreadsheet))",
"Adults – referred: ((adult_referred_spreadsheet))", "Minors: ((minors_spreadsheet))". The subject and reply-to are the
same as today's template. Steve probes it with Notify's `/preview`, using `None in this batch` for a missing group,
before the chart PR merges. Today's templates stay in Notify unchanged and are never deleted while a four-sheet batch's
files are held.

## Rollout

- **Order:** (1) Steve creates both three-sheet templates and probes them; (2) the chart in this PR gets their ids; (3)
  merge. The merge deploys AAT and prod with Gazette on in both.
- **Rolling deploy:** during the rollout an old pod may admit a four-sheet batch. That is fine: it is resendable under
  the four-sheet template afterwards. An old pod cannot resend a three-sheet batch (it does not know `minors` and refuses
  `FILES_UNAVAILABLE`), so do not send or resend a batch while the rollout is in progress; Steve tells the business.
- **Rollback boundary:** once any three-sheet batch exists, rolling the binary back leaves that batch unresendable,
  though the migration is additive and the old binary starts. Before the first three-sheet batch, rollback is free.
- **Verification a unit test cannot give** (Steve, in AAT, after the templates exist):
  1. Send one real batch holding all three groups to a real mailbox. Check the three links download and open in Excel,
     and that a referred minor and a minor not referred are both in the Minor file.
  2. Resend a four-sheet batch sent before the change. Check it arrives with four links under the old wording.

## Acceptance criteria

Every one of these is a named test or a recorded manual check:

- Every selected case lands in exactly one of the three groups, the right one for its type and referral answer. Every
  minor is in `minors` whether referred or not. The adult and minor totals equal what they were before the change for
  the same selection.
- A new batch's files are `gazette-adult-not-referred.xlsx`, `gazette-adult-referred.xlsx`, `gazette-minors.xlsx`, in
  that order, each only when non-empty. The personalisation is exactly `case_count` and the three placeholders, in that
  order, with `None in this batch` for an empty group, sent with the three-sheet template id.
- The Minor workbook has the minor layout's headers and per-case withholding unchanged, including the
  transgender-minor first names.
- A resend of a stored four-sheet batch (fixture rows with the four old kinds) sends the stored bytes (identical
  SHA-256) with the four old placeholders under the four-sheet template id. The existing checksum assertions in
  `GazetteResendDeliveryTest` stay.
- A resend of a three-sheet batch uses the three-sheet template. A resend of a legacy `adult`/`minor` batch, or of a
  batch mixing layouts, is refused `FILES_UNAVAILABLE` before configuration is read.
- With `NOTIFY_TEMPLATE_GAZETTE_FOUR_SHEETS` unset, new batches still preview and send. Only a four-sheet resend is
  refused, the same way an unprovisioned Gazette is refused today.
- The migration test (`GazetteLedgerUpgradeTest` or a sibling): legacy-kind and four-sheet rows survive the upgrade
  untouched, and a `minors` row can be inserted afterwards.

**Out of scope:** admin changes; any change to what a case publishes (the per-case publication rule and its blanking stay
as master has them); Notify provisioning; flux; deed-poll-documentation (Steve updates ADR-0014's sheet list
separately).

## Constraints

- Run Gradle in the **foreground** with a 600000 ms timeout, never in the background. Before starting a build, check
  `pgrep -f 'gradlew|GradleWorkerMain'` and wait if one is running. If a build outlives the cap, stop and record it.
- Never edit `src/test/resources/reference/`. Never edit an existing migration. Take the V-number at execution and
  check `git ls-tree origin/master src/main/resources/db/migration/` first.
- Keep Javadoc and lines within checkstyle (120 columns; a summary line on every public Javadoc). Comments say why.
- No concatenated SQL anywhere (Sonar S2077 fails the gate even for placeholder-only concatenation): bind parameters.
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

### Task 1: Layouts and the three groups

- [x] Add `GazetteLayout` and reshape `GazetteGroup` as Design says. Table test for all five groups (key, filename,
  placeholder, adult layout, which layouts hold it) and for `GazetteLayout.of` (three-sheet set, four-sheet set,
  adult-only, legacy, mixed, unknown, empty).
- [x] `GazetteInput.group()` answers only three-sheet groups. Tests: every type crossed with referred or not, through
  the real repository against Postgres where the existing referred tests do (`GazetteReferredTest`); every minor
  lands in `minors`.
- [x] `GazetteSpreadsheet.generateInputs` in the three-sheet order. Tests: file names and order, each only when
  non-empty; the Minor workbook's headers and the transgender-minor withholding unchanged.
- [x] `GazetteFileEvidence` accepts `minors`. Update its tests.
- Note (iteration 1): new batches store the `minors` kind at admission, so `V68__gazette_minors_sheet.sql` landed
  here to keep the build green; Task 2 still owns the upgrade test. Until Task 3 passes the layout explicitly,
  `GazetteNotify.prepare` works out the layout from the files' kinds (a stored four-sheet batch keeps its four
  placeholders) and `Prepared` keeps the placeholder order.

### Task 2: Migration

- [x] Write the migration as Design says. Extend the upgrade test: legacy and four-sheet rows untouched; a `minors` row
  insertable into all three tables afterwards.

### Task 3: Notify, configuration and resend

- [x] `GazetteConfiguration`: both template ids, `forBatch()` (three-sheet) and `forLayout`. The four-sheet id is
  needed only by a four-sheet resend. Update `GazetteConfigurationTest`, including an unset four-sheet id.
- [x] `GazetteNotify.prepare` takes the layout. Tests (`GazetteNotifyTest`): three-sheet personalisation exactly as the
  acceptance criteria say; four-sheet personalisation unchanged from master; a file outside the layout refused.
- [x] `GazetteResends.admit` and `GazetteResendDelivery` as Design says. Tests: four-sheet resend (stored bytes, old
  placeholders, four-sheet template id); three-sheet resend; legacy and mixed refused before configuration is read.
  Extend `GazetteResendDeliveryTest`'s checksum assertions.
- [x] The repository's fake Notify server test: a new batch's request carries the three-sheet template id and three
  link placeholders, and each link downloads its file.

### Task 4: Chart, docs and the final gate

- [x] `application.yaml` and `charts/deed-poll-api/values.yaml` as Design says, with the `TODO(Steve)` comment while the
  new ids are unknown. Update `DeploymentChartConformanceTest` if it lists Notify variables.
- [x] Update `docs/GAZETTE-RECOVERY.md` (the three-sheet placeholders, the four-sheet template kept for resends, the
  rollout cautions above), `README.md` (the two template variables) and `CLAUDE.md`'s "A Gazette batch is four plain
  workbooks" bullet (three for new batches, the order, the `minors` key, four-sheet batches resent as sent under
  `NOTIFY_TEMPLATE_GAZETTE_FOUR_SHEETS`, legacy still `FILES_UNAVAILABLE`).
- [x] Final gate: the full validation commands with the forced test rerun, counts recorded from the XML. Write a "Done
  as" section at the end of this plan with the counts and anything that differs from Design.

## Done as

Final gate (2026-12-15): `./gradlew build` (no-checkstyle init script), `checkstyle.sh .` OK, `git diff --check`
clean, then `./gradlew test --rerun integration --rerun`, all green. Counts from the JUnit XML: `test` 6624 tests in
679 files, 0 failures, 0 errors, 1 skipped; `integration` 33 tests in 5 files, 0 failures, 0 errors, 0 skipped.

Differences from Design and points to carry into the PR:

- The migration is `V68__gazette_minors_sheet.sql`, which landed in Task 1 (new batches store `minors` at admission,
  so the build needed it there); Task 2 added its upgrade test.
- The four-sheet template key is the hyphenated `gazette-four-sheets`, which `notify.templates` binds as the other
  hyphenated keys do (`NotifyConfigurationTest` pins it among the committed placeholders).
- `DeploymentChartConformanceTest` listed no Gazette variable; it now pins `NOTIFY_TEMPLATE_GAZETTE_FOUR_SHEETS` to
  today's two ids and that `NOTIFY_TEMPLATE_GAZETTE` is set.
- The run left `NOTIFY_TEMPLATE_GAZETTE` on today's four-sheet ids under a `TODO(Steve)`. Steve created
  `gazette_notice_three_sheets` on 2026-12-15 (non-prod `475e0aab-ac81-417a-9dde-2e05ee6a3034`, prod
  `dfaf7a34-4b5f-4ee4-b1f5-c2bbc354a690`); both are now in the chart, the TODO is gone, and
  `DeploymentChartConformanceTest` pins them.
- The AAT checks under Rollout (a real three-group batch; a resend of a pre-change four-sheet batch) remain Steve's
  manual verification after the templates exist.
