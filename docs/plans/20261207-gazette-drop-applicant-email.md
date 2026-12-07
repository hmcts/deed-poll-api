# Plan: remove the Applicant Email column from the Gazette spreadsheets — API

## Overview

Status: not started. Stacked on `fix/gazette-no-open-password` (api#299): start from that branch, and open the PR
against `master` only after #299 has merged (or against its branch until then).

The business confirmed (2026-12-07) that the London Gazette does not need the applicant's email address (ADR-0014 in
deed-poll-documentation). Steve decided the column is removed **altogether** from every Gazette spreadsheet, adult and
minor: not blanked.

Decisions. **Implement them; do not revisit.**

1. `GazetteColumn.APPLICANT_EMAIL` and its header are removed from both layouts. The adult file goes from 27 columns to
   26 and the minor file from 21 to 20. Every other column, its header text and its order are unchanged.
2. The stored `gazetteDetails` option 27 stays a **valid stored value** (`DynamicsValues` and the Dataverse
   conformance tests are not touched): a case that carries a tick for it keeps loading, and the publication rule
   already ignores a tick for a column the sheet lacks. Never renumber the other options.
3. The applicant's email is still stored and used for the case emails (`CaseEmailService`); only the Gazette sheets
   drop it. No migration.

## Context

Read first: `GazetteColumn`, `GazetteSpreadsheet` (it checks the template's header row against `GazetteColumn`, then
fills the template's table), `GazettePublicationRule` (`usableDetails`, `withheld`), the templates
`src/main/resources/gazette-templates/adult.xlsx` and `minor.xlsx` and their README (a table of column counts and
SHA-256), `src/test/resources/gazette/*.json` (synthetic review samples; **not** `src/test/resources/reference/`,
which must never be edited), and the tests that name 27/21 or `APPLICANT_EMAIL`: `GazettePublicationRuleTest`,
`GazetteCustomisedSheetTest`, `GazetteSpreadsheetTest`, `GazetteDeliveryApiTest`, `GazettePreviewApiTest`.

The templates are binary workbooks with a table, a filter, a frozen header and column widths; Applicant Email is the
last column in each. Edit them with a throwaway Java/POI program kept outside the repository (never commit it, and do
not add a dependency): remove the last column's header cell, its empty styled row cell and its column width, shrink the
table's area, its `ref`, its autofilter and its `tableColumns` by one, and check the result reopens with
`XSSFWorkbook`. Keep every hidden-data rule in the templates README (headers and one empty styled row only).

## Design

- Delete the enum constant; `GazetteColumn.columns(adult)` then yields 26 and 20 columns.
- Replace both template workbooks with the shortened ones; update the README table (columns and SHA-256 of each new
  file, computed from the committed bytes) and the sentence about the minor/adult column counts.
- Update the synthetic samples `adult-expected.json`, `minor-expected.json` and `cases.json` to match.
- Tests: the header-vs-mapping check passes with the new templates; a generated adult workbook has 26 columns and a
  minor 20; no cell anywhere in any generated file contains the applicant's email address (use a distinctive address
  in the test case and search every cell); a stored tick for option 27 on a customised case is accepted and changes
  nothing; `GazettePublicationRule.usableDetails` for an adult is 26 values and never contains 27.
- Docs: `docs/GAZETTE-RECOVERY.md`, `CLAUDE.md`, `README.md` wherever they give the column counts or list the columns.
- Do **not** edit deed-poll-admin. Report in the "Done as" note whether admin offers option 27 (Applicant Email) as a
  tick in the customise-publication screen (search `/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace`
  for a clone of deed-poll-admin; if none is found, say so), because a tickable option that does nothing is misleading.

## Acceptance criteria

- No Gazette workbook, adult or minor, referred or not, has an Applicant Email column or any cell holding the
  applicant's email address.
- Every other header and value is unchanged; the adult file has 26 columns and the minor 20.
- A case carrying `gazetteDetails` option 27 still reads, validates, previews and generates.
- The case emails still use the applicant's email.

## Constraints

- Run Gradle in the **foreground** with a 600000 ms timeout, never in the background. Before starting a build, check
  `pgrep -f 'gradlew|GradleWorkerMain'` and wait if one is running. If a build outlives the cap, stop and record it.
- Never edit `src/test/resources/reference/`. Never edit an existing migration.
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

### Task 1: Remove the column

- [x] Shorten the two template workbooks as described in Context, remove the enum constant, and update the README
  table and the synthetic samples.
- [x] Update and add the tests listed in Design (column counts, no email anywhere, option 27 still accepted).

Done as: Applicant Email removed from GazetteColumn (adult 26, minor 20 columns); both template workbooks shortened
(table, autofilter, dimension, col widths, validation ranges) with a throwaway script outside the repo; README table and
SHA-256s, synthetic expected samples and tests updated; new tests for no email in any cell and option 27 accepted.

### Task 2: Docs and the final gate

- [x] Update the docs listed in Design.
- [x] Final gate: the full validation commands with the forced test rerun, counts recorded from the XML. Write a
  "Done as" note per task, including the admin finding from Design.

Done as: CLAUDE.md and docs/GAZETTE-RECOVERY.md updated (README.md gives no Gazette column counts). Final gate with forced
rerun from the XML: test 6085 tests, 0 failures, 0 errors, 1 skipped; integration 32 tests, 0 failures, 0 errors,
0 skipped; checkstyle OK; git diff --check clean. Admin finding: the clone at
.../cft-workspace/deed-poll-admin has no gazetteDetails or customise-publication screen at all (older than this
feature), so whether a released admin offers option 27 as a tick could not be confirmed there; check admin's
customise-publication screen before release, since a tick for 27 now does nothing.
