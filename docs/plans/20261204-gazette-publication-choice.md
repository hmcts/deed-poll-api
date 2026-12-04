# Plan: the Gazette publication choice (Publish / Do not publish / Customise), and no first names for a transgender minor — API

## Overview

Status: complete (api half); awaiting merge, then admin's Enrolment tab.

The business wants the caseworker to say, on the Enrolment tab, what goes to the Gazette for each case, so that nothing
is published that should not be. Steve agreed the design with the business on 2026-12-04. This is the **api half**; the
admin half (the Enrolment tab, the lists' tag and the review's panel) follows once this is merged, and reads the spec
this produces. **Deploy order: this api first.**

Decisions (Steve, 2026-12-04):

1. **A three-way choice per case:** *Publish in the Gazette*, *Do not publish in the Gazette*, *Customise publication in
   the Gazette*. Today's single tick-box, `publishToLondonGazette` (default true, on the Referral tab), is the first two.
2. **Customise** reveals a list of details to publish. They are the sheet's own columns (27 for an adult, 21 for a
   minor), exactly the business's lists. An unticked detail is a **blank cell** on the sheet. The column and the
   template stay, so the Gazette sees the same layout every time.
3. **Customise with nothing ticked is refused.** The caseworker must tick at least one detail, or choose Do not publish.
4. **A transgender minor never has first names published.** For `MinorTransgender` the old and new **forename and middle
   name** (four columns) are always blank; only the **old and new surnames** can appear. This is fixed by the case type:
   no choice, Customise ticks included, can bring them back. Today these cases publish every name (the fixture
   `KBDP2026-00004` in `src/test/resources/gazette/` expects them), so this is a behaviour change to pin.
5. **Adult Transgender has no automatic rule** (Steve chose "applied by the caseworker after the Master's direction").
   The caseworker unticks the first names under Customise. Nothing else changes for adults.
6. **The reviewer sees what will be withheld.** api publishes the list, computed by the same rule the sheet uses, so
   admin never restates it. Admin draws a "Customised publication" tag and a review panel from it.

## Context

Planning baseline: api master `082629e3` ("Resend a sent Gazette batch (ADR-0013)", #292), whose latest migration is
V56. **Take the next free V-number at execution** (V57 at planning; taken as V59 after master moved): `git fetch`, list
`src/main/resources/db/migration`, and never reserve one; never edit a migration once its PR preview has run (previews
migrate AAT's database).

Read `CLAUDE.md` in full first. The parts that bite here: "A new case column has to be declared in four places"; "A
patch is three-state"; the deletion fence (V49's deferred trigger refuses an UPDATE of a fenced case, so a migration must
not UPDATE existing rows); "A case column that mirrors the referral table is recomputed from truth"; "Gazette request
evidence"; and the Gazette sections on frozen inputs and resend.

Read these before designing the tasks:

- `domain/gazette/GazetteColumn.java` (the 27 columns, their `minor` flag and how an enum value becomes its label),
  `GazetteInput.java` (`from` builds the positional values; they are frozen at admission), `GazetteSpreadsheet.java`
  (`generate`, `generateInputs`, `workbook`, `checkHeaders`, how a null value is written) and `GazettePreviews.java` (how
  the preview's `selectionFingerprint` is computed).
- `domain/deedpoll/DeedPollFields.java` (readers, writers, queryable and sortable sets, derived readers),
  `DeedPollSchemas.java`, `FormFields.java` (the Referral tab holds `publishToLondonGazette`; the Enrolment tab does not
  yet), `EditView.java` (line ~151 reads it), `DeedPollValidation.java` (`applyGazetteGate`, around line 189, and the
  hide rule for `dateNoticeSentToLondonGazette`) and `DeedPollService.java` (the merge, the gates, `deriveState`, around
  lines 208 and 410-491).
- `domain/deedpoll/enums/DynamicsValues.java` and `entity/enums/` for how an option set carries its labels, and **`iShall`
  as the precedent for a multiselect** (an `integer[]` column of option-set integers, `intArray(v)` writer, `integers()`
  in the responses, `Kind.OPTION_SET`).
- `api/caseworker/dto/CaseDetailResponse`, `SavedCaseResponse`, `CaseSummaryResponse` and `CaseResponseFields` (the test
  fixture), `DeedPollColumnsTest`, and `PublicationDirection` plus `V54__case_publication_changes_directed.sql`, which
  are the most recent example of this kind of change (a V54 note: its backfill skips fenced cases).
- `CaseSpecifications.java` line ~152: the ready list is `publishToLondonGazette = true`. It must stay exactly that.
- `notify/FormsForCompletionPersonalisation.java`: the forms email branches on the same boolean. Untouched.
- The tests under `src/test/java/.../domain/gazette/` and `src/test/resources/gazette/` (`cases.json`,
  `adult-expected.json`, `minor-expected.json`), which pin the sheet cell by cell.

## Design

**Storage: two new columns, no backfill.**

- `gazetteCustomised boolean NOT NULL DEFAULT false`
- `gazetteDetails integer[] DEFAULT ARRAY[]::integer[]` (nullable and read as empty, like `iShall`)

Both are `ADD COLUMN` with a constant default, so Postgres writes no rows and the migration needs **no UPDATE**, which
the deletion fence's deferred trigger would refuse on a fenced case. Every existing case reads as it behaves today:
Publish, or Do not publish where `publishToLondonGazette` is false.

**The choice is derived, and writable.** `gazettePublication` is a new field with the three values `Publish`,
`DoNotPublish`, `Customise`, an enum with labels in the business's words ("Publish in The Gazette", "Do Not Publish in
The Gazette", "Customise publication in The Gazette"). It has **no column**: its reader derives it from
`publishToLondonGazette` and `gazetteCustomised` (`!publish` is DoNotPublish, then `gazetteCustomised` is Customise, else
Publish), and its writer sets both. `publishToLondonGazette` stays a stored, readable and **writable** column, because the
ready list, the forms email and the notice-date gate read it, and because today's admin (which still posts it from the
Referral tab until the admin half deploys) must keep working. A patch that carries both `gazettePublication` and a
`publishToLondonGazette` that contradicts it is a 400 on `gazettePublication`; carrying only one is the normal case.
**If the field machinery cannot express a derived writable field without a large change, stop and report the options
rather than inventing a second stored copy of the choice.**

**The details are option-set integers with explicit codes.** Add a `code` to each `GazetteColumn` (1 to 27, in today's
declaration order) and never renumber: stored values are these integers, and a test pins every column's code. Labels for
`gazetteDetails` use the business's wording (Display reference, Date of application, Date enrolled, Type, Marital status,
Old forename, Old middle name, Old surname, New forename, New middle name, New surname, Email, Building number/name,
Address line 1, Address line 2, Town/city, Postcode for the applicant; Nationality, Section, Section (Other); Name,
Company, Building number/name, Address line 1, Address line 2, Town/City, Postcode for the representative). Where two
columns would read alike in a flat list (applicant and representative addresses), the label carries the group
("Applicant: Postcode"), because the admin tick-boxes are one list.

**One pure rule decides what is withheld.** `GazettePublicationRule` (domain/gazette, no database, like
`PublicationDirection`): from a case's type, `gazetteCustomised` and `gazetteDetails` it returns the set of
`GazetteColumn`s **withheld** from that case's sheet:

- the type's sheet columns that are not ticked, when Customised; none when not Customised;
- plus, for `MinorTransgender` only, the four forename and middle-name columns, whatever else is true;
- ticks for a column the type's sheet does not have (marital status or applicant address on a minor) are ignored.

It is the single source for the sheet and for what api publishes, so the two cannot disagree. It is never restated in
admin.

**The sheet.** `GazetteInput.from` writes a blank for every withheld column. The positional `values` keep their length,
the header check and the template are unchanged, and the values stay frozen at admission, so a resend (ADR-0013) sends
exactly what was approved. A Do-not-publish case is never on a sheet (the ready list excludes it); if one reaches
`generate` anyway, behave as today and do not start a new refusal rule here.

**The write path.** All of it applies to the merged record, as the existing gates do, and is tested through the real
PATCH and create paths:

- Do not publish clears `gazetteCustomised` and `gazetteDetails` (and keeps clearing `dateNoticeSentToLondonGazette`);
- Publish clears `gazetteDetails`;
- Customise drops, from `gazetteDetails`, ticks the case's type cannot use (the rule's "ignored" ones, and the four
  transgender-minor columns), so a stored list never carries what the sheet will not publish;
- **Customise with no usable detail left is refused**: a 400 addressed to `gazetteDetails`, in a sentence such as
  "Tick at least one detail to publish, or choose Do not publish." It must also catch a type change that leaves nothing
  usable. Validation of the merged record and the clearing gate must agree on order: decide it by reading
  `DeedPollService`, and pin it with a test for each of: a patch that only ticks, a patch that only changes the type, a
  patch that only changes the choice;
- unknown option numbers in `gazetteDetails` are refused like any other option set.

**The audit trail** records a change of the choice and of the details like any other case field (names and before/after
values). Prove it with a test through the real write path; do not assume the derived writer is audited.

**What api publishes.**

- `gazettePublication` on `CaseSummaryResponse`, `CaseDetailResponse` and `SavedCaseResponse` (the lists draw their tag
  from the summary, so no read per row).
- `gazetteDetails` (integers) on the detail and saved responses, as `iShall` is.
- `gazetteWithheld` on the **detail response only**: the list of withheld columns' field names (`newForename`, …), from
  `GazettePublicationRule`, for a Customised case or a `MinorTransgender` case, and an empty list otherwise. It is
  derived (no column), like `lastChangedOn`, so it needs no four-place declaration but does need the response test
  fixtures updated. It informs the reviewer and gates nothing.
- Nothing is queryable or sortable by the new fields, and **nothing is projected to CCD** (the definition stays minimal;
  `DeedPollDefinitionTest` must stay green with no change).
- OpenAPI describes each new field and the enum; `OpenAPIPublisherTest` and the other spec tests stay green.

**A change after a preview must invalidate it.** The Gazette review checks every selected case before and after the
preview, and the confirmation refuses a changed selection. Find how `selectionFingerprint` is computed and **prove with a
test** that changing a previewed case's choice, its ticked details or its type (any of the three) makes the confirmation
refuse as it does for any other change. If the fingerprint does not already cover them, add them to it; do not rely on
`modifiedOn` unless the test proves it.

## Development Approach

- Build the pure rule and its exhaustive table test first (every `DeedPollType` against Publish, Customise with various
  ticks and the transgender-minor case), then wire everything else to it.
- Never edit `src/test/resources/reference/`. The sheet fixtures under `src/test/resources/gazette/` are ours: update
  `minor-expected.json` for the transgender minor (forenames and middle names blank, surnames kept), and add one adult
  and one minor Customised case with a few ticks, plus a transgender-minor case that also ticks forenames and still
  gets blanks.
- The existing case form and today's admin must keep working throughout: a patch with only `publishToLondonGazette`
  behaves as it does today, plus the gate.
- Keep Javadoc and lines within checkstyle (120 columns; a summary line on every public Javadoc).
- Comments say why, not what.

## Validation Commands

Run from this repository root, **in the foreground**, never two Gradle builds at once. They must be green after every
task. Baseline: master `082629e3`.

```bash
export TESTCONTAINERS_RYUK_DISABLED=true JAVA_TOOL_OPTIONS=-XX:UseSVE=0
flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

`checkstyle.sh` must report OK. The final gate forces the tests
(`./gradlew test --rerun integration --rerun` with the same environment) and records the counts from the XML.

**Never write the literal failure-signal word in prose**, even to say a task did not fail. ralphex reads the bare word
as the signal and stops the run.

## Implementation Steps

### Task 1: The rule, the codes and the labels

- [x] Add each `GazetteColumn`'s explicit `code` (1 to 27, today's order) with a test that pins them, and the option-set
  labels for `gazetteDetails` and the enum labels for `gazettePublication` in `DynamicsValues`.
- [x] Add `GazettePublicationRule` with its exhaustive table test, including: every type, ticks the sheet does not have,
  the transgender-minor four columns being withheld whatever is ticked, an empty tick list, and that the result is
  always a subset of the type's sheet columns.

### Task 2: Storage and the field

- [x] Add the migration (next free V-number), the entity columns, and declare the two stored fields everywhere a new case
  column is declared (readers and writers, schemas, the readable/writable/queryable decisions, both detail responses,
  `CaseResponseFields`), with `DeedPollColumnsTest` green.
- [x] Add the derived writable `gazettePublication` and its tests: reading all three values from the two columns;
  writing each; a contradictory `publishToLondonGazette`; a patch with only the old boolean.
- [x] Put the new fields on the Enrolment tab in `FormFields` and take `publishToLondonGazette` off the Referral tab,
  keeping it readable and writable on the wire. Check what `FormFields` and `EditView` drive before changing either.

Done as: V59 adds both columns with no UPDATE. `gazetteCustomised` is a column but deliberately NOT a readable field
(a named exemption in `DeedPollColumnsTest`): the choice is one fact, carried by the derived writable
`gazettePublication`, so the wire holds one name for it and a patch cannot contradict itself. `gazetteDetails` and
`gazettePublication` are not queryable or sortable (`DeedPollFields.queryableFields`). `publishToLondonGazette` is off
the Referral tab but stays resolvable by name in `FIELD_BY_NAME` (read-only), so queries, sorts and list columns that
name it keep working. A patch with only `gazettePublication` is expanded to carry the boolean in `DeedPollSchemas`, so
every later gate reads one fact; a contradicting boolean is a 400 on `gazettePublication`.

### Task 3: The write path

- [x] Extend the gate and the validation as described, with a real-PATCH test for each rule and each order case listed
  under "The write path", and the audit test.

Done as: `GazetteChoiceGate` (domain/deedpoll, called through `DeedPollValidation.applyGazetteChoiceGate` and
`gazetteChoiceErrors`) judges the MERGED record, the boolean deciding first, so clearing and refusal share one view
whatever the patch touched. The ported `applyGazetteGate` is unchanged (conformance tests pin it). Unknown option
numbers are not refused (option sets never check membership); the gate drops any number the type's sheet cannot
publish. `GazetteChoiceWritePathTest` parses bodies as the controller does and covers each rule, each order case and
the audit rows.

### Task 4: The sheet and what api publishes

- [x] Make `GazetteInput.from` blank the withheld columns, update the fixtures and expected files, and add the new cases.
  The transgender minor's expected sheet must now hold surnames only.
- [x] Publish `gazettePublication` (summary, detail, saved), `gazetteDetails` (detail, saved) and the detail-only
  `gazetteWithheld`, with response tests, OpenAPI tests and the spec descriptions.
- [x] Prove the stale-preview behaviour with a test as described, and fix the fingerprint if it does not already cover
  the three inputs.

Done as: `GazetteInput.from` blanks every column `GazettePublicationRule.withheld` names; `minor-expected.json` now holds
the transgender minor's surnames only, and `GazetteCustomisedSheetTest` covers adult and minor Customise, ignored ticks
and the fixed blanks. `gazettePublication` is on all three responses, `gazetteDetails` on detail and saved, and
`gazetteWithheld` on detail only. The preview's confirmation digest covers every mapped cell, so a change of choice,
ticks or type that alters the sheet refuses with `SELECTION_CHANGED` (proved in `GazettePreviewApiTest`); a change that
leaves the sheet identical (Publish to Customise with every detail ticked) correctly does not.

### Task 5: Documentation and the gate

- [x] Update `CLAUDE.md` (the Gazette paragraphs and "A new case column…" if it needs a note) with: the three-way choice
  and its derived field, `gazetteDetails`' fixed codes, the single rule class, the transgender-minor rule and that
  adult transgender is a caseworker decision, and the deploy order. Add a line to `docs/` where the Gazette sheet is
  documented, if there is one.
- [x] Run the final forced gate, record the counts, and write a PR body that states the deploy order (api first) and the
  behaviour change for transgender minors.

Done as: CLAUDE.md has a Gazette publication choice paragraph after the resend paragraph (no separate sheet doc exists).
Final forced gate green: unit 6013 tests (2 skipped, 0 failures), integration 32 (0 failures), checkstyle OK.

PR body: api half of the Gazette publication choice. Deploy order: this api first, then admin's Enrolment tab. Behaviour
change: a MinorTransgender case's sheet now blanks old and new forenames and middle names (surnames only), whatever is
chosen. Adult transgender cases are unchanged; the caseworker unticks first names under Customise. V59 adds two columns
with no UPDATE; today's admin posting only publishToLondonGazette keeps working.

## Success criteria

- A Customised case's sheet shows only its ticked details, as blank cells elsewhere, with the template unchanged.
- A `MinorTransgender` case's sheet never carries an old or new forename or middle name, whatever the choice.
- Customise with nothing usable ticked is refused, from a patch that ticks, changes the type or changes the choice.
- Today's admin, posting only `publishToLondonGazette`, behaves as before.
- Changing the choice, the ticks or the type after a preview makes the confirmation refuse.
- api publishes the choice, the ticks and the withheld list, from one rule shared with the sheet.
- The full gate is green with the counts recorded.
