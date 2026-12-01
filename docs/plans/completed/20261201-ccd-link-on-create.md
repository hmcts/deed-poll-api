# Plan: link a new case to CCD when it is created, and keep retrying on a timer — API

## Overview

Status: implemented (execution from `5489d1d`; Tasks 1 to 4 done). Final gate, forced rerun: test 5876 (0 failures, 0 errors, 1 skipped), integration 32 (0 failures); checkstyle and `git diff --check` clean. No flux change is needed: the timer and the create follow `CCD_LINKING_SWEEP_ENABLED`, which flux already sets.

On 2026-11-30 a member of staff created a case in prod at 15:18:05Z and could not upload a document to it. The
uploads at 15:18:29Z and 15:18:42Z were refused with 409: "This case is not ready for documents yet, because it has
no CCD case". CDAM needs the case's CCD case, and the case was not linked until somebody happened to load the case
list at 15:20:11Z. Today `CcdLinkingSweep.sweep()` runs only from `CaseworkerReadController.cases` (the case list
request).

Steve's decision (2026-11-30): **a new case must trigger its own CCD link automatically, and linking must keep
retrying if CCD has a problem**, without depending on anybody opening the case list.

The ledger is already the queue (`deedpoll_ccd_creation_attempt`, `ccd/CcdCreationAttempts`). It provides:
- `dueForLinking`, which gives records that are unlinked with no live attempt or a due `Pending` one, oldest first;
- claims with leases;
- `release` with `notBefore` back-off;
- `max-attempts`, then `NeedsRepair`;
- reconciliation of `AwaitingConfirmation` and expired claims;
- the admin repairs.

This plan adds triggers for that queue. It does not add a second queue.

Out of scope: reference numbers (`20261201-reference-serial-range.md`) and admin's 409 wording on upload (an admin
change).

## Context

Planning baseline: API `3bebb42`. Fetch and record the execution SHA before starting. Read `CLAUDE.md` in full,
especially:
- "The CCD binding is written once and never overwritten";
- "The linking sweep is off by default";
- "`submissionMayHaveReached` is committed before `submitCaseCreation`";
- "`provenNothingCreated`";
- "The case list request links records, so a new caller of the sweep must be outside any transaction".

Read first (relative to `src/main/java/uk/gov/hmcts/reform/deedpoll/`):

- `ccd/CcdLinkingSweep.java`, `ccd/CcdLinkingSweepProperties.java`, `ccd/CcdLinkingService.java` (`link`,
  `reconcileOne`, `Result`), `ccd/CcdLinkingRule.java` (retry and back-off), `ccd/CcdCreationAttempts.java`,
  `ccd/CcdLinkingProperties.java`, `ccd/CcdAttemptRepairs.java`, `ccd/CcdConfiguration.java`.
- `api/caseworker/controller/CaseworkerReadController.java` (where the sweep is called today, after `outbox.drain()`)
  and `api/caseworker/controller/CaseworkerCaseController.java` (`create`), plus `domain/deedpoll/DeedPollService.java`
  (`create` is `@Transactional`).
- Existing timers for the pattern: `domain/documents/deletion/DocumentDeletionRecoveryTimer.java`,
  `domain/gazette/GazetteRecovery.java`, `domain/referrals/ReferralUnassignment.java` (refuses a caller
  transaction, never throws, one WARN naming the exception class).
- `application.yaml` `deedpoll.ccd.linking` and `…linking.sweep`; the chart; `docs/CCD-SMOKE.md`.
- Flux, read only: `platops/cnp-flux-config/apps/deed-poll/deed-poll-api/{aat,ithc,demo,prod}.yaml`. The sweep is
  enabled in aat, ithc and prod (`CCD_LINKING_SWEEP_MAX_RECORDS` 1, 1 and 10) and disabled in demo.

## Development Approach

### One switch

Both new triggers are governed by the existing `deedpoll.ccd.linking.sweep.enabled` (`CCD_LINKING_SWEEP_ENABLED`):
- on where linking already runs (aat, ithc, prod);
- off by default and in demo, where CCD is not onboarded and every attempt would go `NeedsRepair`.

Do not add a second enable flag that can disagree with the first. The new timer may have its own interval and limits.

### Trigger 1: link straight after a create

- After `POST /caseworker/cases` has committed, link that one record:
  - `CcdLinkingService.link(id)`, or a one-record sweep entry point;
  - **outside any transaction**, never inside `DeedPollService.create`'s transaction, and not in a
    `TransactionSynchronization.afterCommit` callback, where a transaction is still bound and the sweep's guard
    would throw. Verify that against the actual code before choosing.
  - The natural place is the controller, after the service has returned, as the case list does.
- **Best effort, and it never changes the create's answer.** The create's 201 and body are the same whether linking
  succeeds, is refused, or throws. A failure is logged in fixed prose with the exception class only, as the sweep
  logs. Bound it by the sweep's `max-duration` or a smaller setting, so a slow CCD cannot hold the create response
  for longer than that. If it does not link, the record is simply still due, and trigger 2 takes it.
- Never on a create refused by the creation switch, by validation, or by the deletion fence.
- Admin waits for the create's answer. Check admin's create timeout and keep the bound inside it.

### Trigger 2: a timer over the queue

- A `CcdLinkingTimer` (or a scheduled method on the sweep's owner), following `ReferralUnassignment`'s rules:
  - it refuses a caller transaction;
  - it never throws;
  - it logs one WARN with the exception class only.
- Each run calls the same `sweep()`: link the due head, then reconcile outstanding attempts, with the same
  stop-on-`RETRY_LATER`/`CCD_UNANSWERED` rule and `max-duration`.
- Settings:
  - `deedpoll.ccd.linking.timer.interval` (`CCD_LINKING_TIMER_INTERVAL`, default `PT1M`), with an initial delay;
  - optionally its own `max-records` (default the sweep's).
- Every pod runs it. Claims and leases already make that safe. Add a test with two concurrent sweeps on real
  Postgres if one does not exist.
- The case list keeps calling the sweep. Do not remove that trigger.

### Retrying through a CCD outage

Today a refusal that created nothing (`RETRY_LATER`) waits `retry-after × tries` (PT5M, PT10M, …) and the record
goes `NeedsRepair` after `max-attempts` (3). That is about 30 minutes. A timer makes that happen *sooner* in an
outage, because a run now comes every minute instead of on the next list request. `NeedsRepair` needs an admin to
retry each record from scratch, one at a time.

So the timer must not turn a CCD outage of a few hours into a pile of `NeedsRepair` records:

- Cap the back-off with `deedpoll.ccd.linking.max-retry-after` (`CCD_LINKING_MAX_RETRY_AFTER`, default `PT1H`), so
  the wait grows from `retry-after × tries` but never beyond the cap.
- Raise the default `max-attempts` so the total window covers a working day of outage, for example 12 tries at that
  back-off. Write the arithmetic down in the property's comment and in `docs/CCD-SMOKE.md` (or the linking runbook).
- Leave `submissionMayHaveReached`, `provenNothingCreated` and reconciliation untouched. An unknown outcome still
  settles or becomes `NeedsRepair` by the existing rules, and **never by resubmitting**.
- Only the head record spends a try per run, because the sweep stops at the first `RETRY_LATER`. Keep that, and test
  that an outage spends one try per due run, not one per record.
- When an attempt moves to `NeedsRepair`, log it once at WARN with the attempt id (never case data). That gives the
  team something to alert on. Nothing alerts today.

### What stays the same

- No Flyway migration is expected. If one is needed, it takes the next free V-number at execution time. Never edit
  an existing V-file.
- No change to the CCD definition, the binding rules, the repair endpoints or the deletion fence's claim check.
- The upload's 409 "not ready" stays: a case can still be unlinked for seconds, or for longer during an outage.

## Validation Commands

Run from this repository root, **in the foreground** (never background a Gradle command, and never run two Gradle
builds at once in this devcontainer). They must be green after every task. Gradle's Checkstyle worker crashes with
SIGILL here, so the init script disables it and `checkstyle.sh` runs the same pinned Checkstyle directly. Baseline:
master `3bebb42`, whose Jenkins master build was green on 2026-11-30.

```bash
export TESTCONTAINERS_RYUK_DISABLED=true JAVA_TOOL_OPTIONS=-XX:UseSVE=0
flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

Use WireMock for CCD, IDAM and S2S. There are no live calls. The final gate forces the tests
(`./gradlew test --rerun integration --rerun`) and records counts from the XML in
`build/test-results/{test,integration}`.

## Implementation Steps

### Task 1: Settings and back-off cap

- [x] Add `max-retry-after` (validated positive and ≥ `retry-after`) and the timer settings. Apply the cap in
  `CcdLinkingRule`'s `notBefore` calculation. Raise the default `max-attempts` and document the arithmetic.
  (Shipped as 15, not the 12 suggested above: 11 growing waits of 5 to 55 minutes plus three capped hours is about
  8.5 hours, a working day.)
- [x] Unit-test the rule: the back-off grows, then holds at the cap. Add chart or README rows for new environment
  variables.

### Task 2: The timer

- [x] Add the timer, gated on `CCD_LINKING_SWEEP_ENABLED`, calling `sweep()` outside any transaction, never throwing.
- [x] Tests:
  - off when the sweep is disabled;
  - links a due record with no list request;
  - an outage (WireMock 503 from data-store or IDAM) spends one try per run on the head record only, and the next run
    waits `notBefore`;
  - two pods (two concurrent sweeps on real Postgres) create exactly one CCD case per record;
  - a fenced record is never claimed.

### Task 3: Link after create

- [x] After a successful create, link that record outside the transaction, best effort and bounded.
- [x] Tests:
  - the CCD case is created within the create request when CCD answers;
  - with CCD down the create is still 201 with the same body, and the record is due for the timer;
  - a refused create (switch off, validation) calls nothing in `ccd/`;
  - the create's response time is bounded when CCD stalls (WireMock delay).
- [x] Log `NeedsRepair` transitions once at WARN with the attempt id.

### Task 4: Documentation and handoff

- [x] Update `CLAUDE.md`:
  - "The linking sweep is off by default": there are now three triggers under one switch;
  - "The case list request links records…": the case list is no longer the only caller, and every caller is outside
    a transaction.
- [x] Update the README config table and `docs/CCD-SMOKE.md`. The PR body says no flux change is needed.

## Success criteria

- In an environment where the sweep is enabled, a newly created case has its CCD case within the create request
  when CCD is healthy, and within about one timer interval of CCD recovering otherwise. Nobody has to open the case
  list.
- A CCD outage of several hours leaves records `Pending` and retrying, not `NeedsRepair`. The binding and
  resubmission safety rules are unchanged.
- Demo and other unonboarded environments call nothing in `ccd/`.
- The full suite, checkstyle and `git diff --check` are green.
