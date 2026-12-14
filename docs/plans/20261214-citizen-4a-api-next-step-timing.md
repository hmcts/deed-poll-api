# Plan: how long the next step usually takes, api half (phase 4a)

## Overview

On the citizen's dashboard (phase 3), an application waiting at the court for a step whose usual length is known says how
long that step usually takes. The figure is **the median the management information dashboard already computes**
(Steve, 2026-12-01): `domain/mi`, `StageInterval`, `percentile_cont(0.5)` in `ManagementInformationRepository`. This plan is
the api half: an internal aggregate and one new property on the dashboard's list items. The line itself is web's (phase 4b).

Every decision below was settled by Steve on 2026-12-14.

**Depends on phase 3a** (hmcts/deed-poll-api#312, `docs/plans/completed/20261214-citizen-3a-api-dashboard.md`): this
branch is stacked on it, and its view model must be read first: `docs/CITIZEN-DASHBOARD.md`, `GET /citizen/applications`,
`domain/citizen/CitizenApplicationStatus`, `CitizenStatuses`, `CitizenApplications` (the merge),
`CitizenApplicationView`, `api/citizen/dto/ApplicationSummaryResponse`, `repository/CitizenSubmissionRepository.listed`
(the submitted-applications query; it must also return the step start dates and the stored state this plan needs), and
the tests `api/citizen/controller/CitizenDashboardListTest`, `domain/citizen/CitizenStatusesTest`.

**Out of scope:** new MI intervals (Steve chose not to add `READY_FOR_MASTER_TO_SIGNATURE_REQUESTED` or
`DECISION_TO_SIGNATURE_REQUESTED`), a whole-process estimate, a p95 message, estimates for steps that wait on the citizen,
any change to the staff MI endpoints or their figures.

## Context (read these before changing anything)

- `src/main/java/uk/gov/hmcts/reform/deedpoll/repository/ManagementInformationRepository.java`: `STAGE_DURATIONS` (the `spans`
  CTE and its `VALUES` list of intervals), `live(...)` (the deletion fence), the K2 comment above it.
- `domain/mi/StageInterval.java`, `domain/mi/DurationFigures.java`, `domain/mi/ManagementInformationService.java`
  (`stageDurations`: one read-only repeatable-read transaction, `MiStatementTimeout.apply()` first),
  `domain/mi/MiStatementTimeout.java`, `domain/mi/MiProperties.java`.
- Phase 3a's view model: `domain/citizen/CitizenStatuses.java`, `domain/citizen/CitizenApplicationStatus.java`,
  `api/citizen/dto/ApplicationSummaryResponse.java`, `domain/citizen/CitizenDraftService.java` (the list),
  `repository/CitizenApplicationRepository.java` / the submitted-applications query, `docs/CITIZEN-DASHBOARD.md`.
- Case dates: `entity/DeedPoll.java` (`dateReceived`, `signaturerecieveddate`, `state`).
- Tests to copy: `src/test/java/uk/gov/hmcts/reform/deedpoll/domain/mi/ManagementInformationStageDurationsTest.java` and
  `MiFixtures.java` (Postgres fixtures), `api/caseworker/controller/CaseworkerManagementInformationControllerTest.java`,
  `api/caseworker/controller/MiStatementTimeoutTest.java`, `api/caseworker/dto/MiResponsesTest.java`,
  `src/integrationTest/java/uk/gov/hmcts/reform/deedpoll/domain/mi/ManagementInformationPerformanceTest.java`, and phase
  3a's citizen list tests.
- `CLAUDE.md`: "Management information is aggregate-only" and the `/citizen/**` section.

## Decisions (implement these, do not revisit)

1. **An internal aggregate, with no endpoint.** `domain/mi/StageTimings` computes, per `StageInterval`,
   `{medianDays, count}` over intervals that **ended in the last 90 days** (end date in `[today - 90, today]`, `Europe/London`),
   from a new constant query that **shares the `spans` definition** with `STAGE_DURATIONS` (extract the shared SQL into one
   constant, so the two cannot drift) but groups by interval only, with no period. Through `live(...)`, so fenced cases are
   excluded. Migrated cases **included** (Steve: the figure covers all applications). Negative intervals excluded exactly
   as `STAGE_DURATIONS` excludes them. Only phase 3a's view model reads it. **Nothing publishes `count`**, which is the
   court's throughput; it is used only for the threshold.
2. **Shown only when it means something.** Fewer than the threshold intervals, or a null median, and nothing is shown for
   that step. Threshold `deedpoll.citizen.timing.min-intervals` (`CITIZEN_TIMING_MIN_INTERVALS`), default **20**, 1–10000,
   start-up fails outside that (validated `@ConfigurationProperties`). Not set in the chart.
3. **Cached for an hour per pod**, without a new dependency: a small holder with an injected `Clock`, computed on first use
   and recomputed when an hour old. Concurrent first readers may each compute once; no lock held across the query. The
   query runs in its own read-only transaction with `MiStatementTimeout.apply()` first.
   **A failure never fails the dashboard:** the list answers with no timings, one WARN naming the exception class only, and
   the next request after a minute tries again (cache the failure for one minute, not an hour).
4. **Only where an interval ends where the citizen's step ends.** One statement of the rule, beside `CitizenStatuses`:

   | Citizen status, with the case's stored state | Interval | The step started on |
   |---|---|---|
   | `RECEIVED` while the state is `Received` (not `ReadyForMaster`) | `RECEIVED_TO_READY_FOR_MASTER` | `dateReceived` |
   | `BEING_ENROLLED` | `SIGNATURE_RECEIVED_TO_ENROLED` | `signaturerecieveddate` |
   | everything else, every draft | none | — |

   A test walks every `CitizenApplicationStatus` and every `DeedPollState` so a new one must be classified.
5. **On the wire**, each list item gains `next_step`, null or `{ "usual_days": N, "longer_than_usual": bool }`:
   - `usual_days` is the median in whole calendar days **rounded up** (`ceil`), at least 1.
   - `longer_than_usual` is true when the calendar days since the step started (today in `Europe/London` minus the start date)
     exceed `usual_days`. Web then shows "This is taking longer than usual." with no number.
   - Null when the rule gives no interval, the step's start date is null, the figure is below the threshold or the median is
     null, or the aggregate failed.
   - Never any count, percentile other than the median, or date.
6. **Nothing else changes**: the staff MI endpoints, their SQL results and their tests are byte-for-byte the same answers.
   The citizen list's default and `include=submitted` shapes gain only `next_step`.

## Constraints

- **Run Gradle in the foreground** with a 600000 ms timeout, never in the background. Before starting one, check
  `pgrep -f 'gradlew|GradleWorkerMain'` and wait if another build is running. If a build outlives the cap, stop and record it.
- No migration. Do not change `StageInterval`'s members or the K2 rule.
- A container or Testcontainers timeout is an environment failure: re-run once, then record it rather than changing tests.

## Development Approach

- One task at a time, in order. Commit after each.
- Postgres-backed tests for the query, as the MI repository tests are.

## Validation Commands

Run from this repository root, in the foreground, one at a time. They must be green after every task.

```bash
JAVA_TOOL_OPTIONS=-XX:UseSVE=0 TESTCONTAINERS_RYUK_DISABLED=true flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

`checkstyle.sh` must print `checkstyle: OK`.

## Implementation Steps

### Task 1: The aggregate
- [ ] Extract the shared `spans` SQL; add the per-interval 90-day query; `StageTimings` with the threshold properties and
  the hour cache (decisions 1–3).
- [ ] Tests (Postgres): the window's both edges; a fenced case excluded; migrated included; a negative interval excluded;
  below the threshold gives nothing; a null median gives nothing; the cache serves a second read without a query and
  recomputes after an hour (`Clock`); a failure is cached for one minute and never thrown; the staff stage-durations
  answers unchanged (existing tests stay green untouched); no controller or route exposes `StageTimings` (an ArchUnit or
  reflection test over `api..`).

### Task 2: The view model
- [ ] The rule (decision 4) and `next_step` (decision 5) on every list item, drafts and submitted.
- [ ] Tests: one per status/state row, rounding up (a median of 4.5 shows 5, of 0 shows 1), `longer_than_usual` either side
  of the boundary (equal is false), a null start date, the aggregate failing, and that no count appears in the JSON.

### Task 3: Spec and docs
- [ ] OpenAPI: `next_step` nullable, its two properties described, no count.
- [ ] `docs/CITIZEN-DASHBOARD.md` (the timing rule, the threshold, the cache, the copy web shows), `CLAUDE.md` (the MI section:
  the internal aggregate and that it publishes no count), `docs/DEPLOYMENT.md` (`CITIZEN_TIMING_MIN_INTERVALS`).

## Success criteria

- A received or being-enrolled application with enough history shows a rounded-up usual number of days, or "longer than
  usual", and nothing otherwise.
- No count or court-wide figure other than that median reaches a citizen; the staff MI is unchanged.
- Every validation command green.
