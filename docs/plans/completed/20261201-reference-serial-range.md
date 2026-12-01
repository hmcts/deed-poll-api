# Plan: give this service's reference serials a range of their own — API

## Overview

Status: implemented on `plan/reference-serial-range`, 2026-12-01, from master at `3bebb42` (the execution SHA).
Prod case creation is still off; awaiting review and merge.

On 2026-11-30 prod issued `KBDP2026-00001` for a smoke-test application. The per-year counter
(`deedpoll_referencecounter`) was never seeded after creation was re-enabled in prod (#174, 2026-11-18), so it
started at serial 1. The Power App still allocates KBDP/KBDR serials from 00001 each year. Most of its cases have not
been migrated yet, so every reference this service allocated in prod duplicates a Power App case still to come.
The unique index `deedpoll_deedpoll_displayReference_key` protects only against rows already in this database.
The migration's pre-check would stop when the clashing Power App case arrives.

Steve's decisions (2026-11-30):

1. Prod case creation is off again first (deed-poll-api#181, deed-poll-admin#428). This plan does not re-enable it.
2. This service's serials get **a range of their own within each year**, starting at a floor: **50001** (Steve,
   2026-12-01). The reference keeps its shape, `{KBDP|KBDR}{yyyy}-{nnnnn}`. There is no new prefix and no seeding
   from the Power App's maximum.
3. Migrated cases keep their Power App references unchanged (the 11-05 decision stands).

Why 50001: the Power App's busiest year (2024) reached serial 14,675, and its 2026 maximum was about 11,660 on 11-05.
A floor of 50001 leaves room for more than three times that before the two ranges meet. This service then has 49,999
serials a year before the five-digit shape runs out.

## Context

Planning baseline: API `3bebb42` (master including #179, #180). Fetch and record the execution SHA before starting.
Read `CLAUDE.md` in full.

Read first (Java paths relative to `src/main/java/uk/gov/hmcts/reform/deedpoll/`):

- `domain/deedpoll/ReferenceNumberService.java`, `domain/deedpoll/ReferenceNumbers.java` (compose, parse,
  `formatSerial`, the `\d{5}` pattern), `repository/ReferenceCounterRepository.java` (the one-statement upsert and
  why it is not `@Modifying`), `entity/ReferenceCounter.java`, `V3__children.sql` (the counter table).
- `domain/deedpoll/DeedPollService.java` (`create`, the creation switch and where the allocation happens; update
  re-prefixes without allocating).
- Tests: `repository/ReferenceCounterRepositoryTest`, `api/caseworker/controller/CaseCreationSwitchTest`,
  `CaseworkerCaseControllerTest`, `conformance/DeploymentChartConformanceTest`. About 50 tests assert
  `…-00001`-style references from a fresh counter.
- `charts/deed-poll-api/values.yaml` and `src/main/resources/application.yaml` (`deedpoll.cases`).
- `.context/migration/NOTES.md` in the workspace, references only: lines on references and the counter. **Never read
  `.context/migration/data/`: it holds case data.**

The prod state this plan must handle: a 2026 counter row exists with `lastSerial = 1`, and one case holds
`KBDP2026-00001` (soft-deleted by application deletion; its row is removed separately by Steve).

## Development Approach

- Add `deedpoll.cases.reference-serial-floor` (`REFERENCE_SERIAL_FLOOR`), an int property validated at startup.
  It must be between 1 and 99999. Bind it in a typed `@ConfigurationProperties` record or the existing cases
  properties, whichever the code already uses for `creation-enabled`.
- **Default 50001 in `application.yaml`**, so a deployment that forgets the setting is still safe. Tests that pin
  `…-00001` must either set the floor to 1 explicitly (one shared test property, not 50 edits) or be updated to the
  floored serial. Prefer setting it once for the test source sets if the code base has a pattern for that. Otherwise
  update the expectations, keeping each test's meaning.
- The chart states `REFERENCE_SERIAL_FLOOR: "50001"` for every environment. Pin it in
  `DeploymentChartConformanceTest` and bump the chart version.
- **Allocation stays one atomic statement under the same lock.** Change the upsert so the first allocation of a year
  is the floor, and the next serial is never below the floor:
  `INSERT … VALUES (:year, :floor) ON CONFLICT ("year") DO UPDATE SET "lastSerial" = GREATEST("deedpoll_referencecounter"."lastSerial" + 1, :floor) RETURNING "lastSerial"`.
  That moves prod's existing 2026 row (`lastSerial = 1`) straight to 50001 with no data migration. Keep it a
  selecting query, not `@Modifying` (the repository's Javadoc explains why), and keep `Propagation.MANDATORY`.
- **Refuse a serial above 99999** rather than composing a six-digit reference that `parse` cannot read back. Raise a
  conflict-type domain error before anything is written, so the create rolls back and the counter does not move.
  Name the year in the log, not any case data.
- `ReferenceNumbers.parse` / `reprefixForUpdate` are unchanged. Migrated references below the floor still parse and
  re-prefix as before.
- No new Flyway migration is expected. If one turns out to be needed, it takes the next free V-number at execution
  time. Never edit an existing V-file.
- Do **not** change `CASE_CREATION_ENABLED`. Re-enabling prod creation is a separate change for Steve after this
  deploys.
- Update the comments that give the reason for prod's switch (chart, `application.yaml`, `DeedPollService`, README's
  config table) to say what re-enabling now depends on: this change deployed, and the floor checked against the
  Power App's current yearly maximum.

## Validation Commands

Run from this repository root, **in the foreground** (never background a Gradle command, and never run two Gradle
builds at once in this devcontainer). They must be green after every task. Gradle's Checkstyle worker crashes with
SIGILL here, so the init script disables it and `checkstyle.sh` runs the same pinned Checkstyle directly (it fails on
any WARN). Baseline: master `3bebb42`, whose Jenkins master build was green on 2026-11-30.

```bash
export TESTCONTAINERS_RYUK_DISABLED=true JAVA_TOOL_OPTIONS=-XX:UseSVE=0
flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

The final gate forces the tests (`./gradlew test --rerun integration --rerun`) and records counts from the XML in
`build/test-results/{test,integration}`.

## Implementation Steps

### Task 1: The floor setting

- [x] Add and validate `deedpoll.cases.reference-serial-floor` (default 50001, 1–99999; out of range refuses to
  start, with a test). Add `REFERENCE_SERIAL_FLOOR: "50001"` to the chart, bump its version, and pin both in
  `DeploymentChartConformanceTest`. Add the README config row.

### Task 2: Allocate from the floor, atomically

- [x] Change `allocateNextSerial` to take the floor and use the `GREATEST` upsert. `ReferenceNumberService` passes
  the configured floor.
- [x] Refuse a serial above 99999 before the case is written. The create rolls back and the counter row is unchanged
  (test against real Postgres).
- [x] Tests on real Postgres in `ReferenceCounterRepositoryTest`:
  - the first allocation of a year is the floor;
  - an existing row below the floor (`lastSerial = 1`, as in prod) next allocates the floor, then floor+1;
  - a row above the floor keeps incrementing;
  - years are independent;
  - two concurrent allocations get distinct serials (keep or extend the existing concurrency test);
  - a failed create gives its serial back.
- [x] Fix the tests that pinned `…-00001`, as the approach section says.

### Task 3: Documentation and handoff

- [x] Update the comments that give the reason for the prod switch, plus `CLAUDE.md` where it describes reference
  allocation, and the README.
- [x] Note in the PR body (drafted below, under PR body notes):
  - the prod switch stays off;
  - what Steve checks before re-enabling it: the Power App's current maximum serial for the current and previous
    year is below 50001;
  - that the existing `KBDP2026-00001` row is removed separately.

## PR body notes

- Prod case creation stays off: `CASE_CREATION_ENABLED` is unchanged, and re-enabling it is a separate change.
- Before re-enabling prod creation, check that the Power App's current maximum KBDP/KBDR serial is below 50001 for
  the current year and the previous one.
- The existing `KBDP2026-00001` row in prod is removed separately, not by this change. Prod's 2026 counter row
  (`lastSerial = 1`) needs no migration: the next allocation is 50001.

## Success criteria

- A new case in any environment gets serial ≥ 50001 for its year, and the reference keeps the 14-character shape.
- Prod's existing 2026 counter row allocates 50001 next, with no data migration.
- Concurrent creates never share a serial. A refused or failed create moves nothing.
- The full suite, checkstyle and `git diff --check` are green. Prod creation is still off.
