# Plan: flag a case whose Master directed changes to the Gazette publication — API

## Overview

Status: complete.

Admin #434 shows a Master's direction on the Enrolment tab and on the Gazette batch review for one case. The batch's
**selection list** cannot show it, because the case summary carries nothing about referrals, and reading referrals
once per row is not acceptable. Steve agreed on 2026-12-02 that this is the next piece: api publishes a read-model on
the case so the list can mark the cases where the Master directed changes to the standard publication.

This plan is the api half. It adds a denormalised boolean on `deedpoll_deedpoll`, recomputed from the referral table on
every referral write, and publishes it on the case summary, detail and saved-case responses. The admin half (a GOV.UK
tag on the selection list and the ready list) follows once this merges.

## Context

Planning baseline: API `dffe474` (master including #290). Fetch and record the execution SHA. Read `CLAUDE.md` in full,
especially:
- "A case column that mirrors the referral table is recomputed from truth, never pushed";
- "A new case column has to be declared in four places";
- the fence bullets;
- "The Master's Gazette answer is 'changes to the standard publication'".

Read first (relative to `src/main/java/uk/gov/hmcts/reform/deedpoll/`):

- `domain/referrals/CurrentReferralState.java` and `ConfirmationWait.java`: pure rules with no database, and their
  tests.
- `domain/referrals/ReferralService.java`: `refreshCurrentReferralState` (around line 1183), `refreshAwaitingConfirmation`
  (around 1234), every caller of either (create, send, claim, decide, revise, withdraw direction, close, withdraw,
  unassign), and the bulk `refreshCurrentReferralStates` in `unassignOverdue`.
- `repository/DeedPollRepository.java`: `writeCurrentReferralState` and the bulk refresh.
- `entity/DeedPoll.java` and the V9/V17 migrations that added the two existing read-models.
- `api/caseworker/dto/{CaseSummaryResponse,CaseDetailResponse,SavedCaseResponse}.java`, `domain/deedpoll/DeedPollFields.java`,
  the `CaseResponseFields` test fixture and `DeedPollColumnsTest`.
- The Gazette ready list: `filter=readyForPublication` on `GET /caseworker/cases` (`CaseworkerReadController`, the
  filter resolution). It returns `CaseSummaryResponse` rows.

## Development Approach

### The rule (pure)

`PublicationDirection.of(referrals)` (or a similar name) answers **true** exactly when the case's **latest directed
live referral** has `changesToStandardPublication == true`, and **false** otherwise. That covers:
- no directed referral;
- an answer of false;
- an answer of null, which is unanswered or a rejection (api#290).

"Directed" means `Decided` or `Closed`, because a closed referral's direction still applies. "Latest" means the
greatest `decisionDate`, with ties broken by the referral id so the answer is deterministic. A `Withdrawn` referral and
a direction the Master withdrew (back to `Claimed`, columns cleared) are naturally excluded.

This is the same rule admin's `buildDirectionNotice` uses for live referrals
(`deed-poll-admin:libs/deed-poll/src/referrals/direction-notice.ts`). State that in the Javadoc so the two do not
drift.

Previous-system referral fields are **not** included: they carry no publication answer, so admin's notice already
treats them as unanswered.

Unit-test it like `CurrentReferralState`, over:
- every state;
- several referrals with different dates and answers;
- a Rejected latest that follows an earlier Approved with Yes, which gives false: the latest decides;
- a revised direction;
- ties.

### The column

- New migration at the **next free V-number at execution time**. On today's master that is V54, but check first and
  never reuse or edit one. It adds `"publicationChangesDirected" boolean NOT NULL DEFAULT false`, or a better name in
  the schema's mixed-case style, decided once.
- It **backfills** every existing case from the referral table with one `UPDATE … FROM (…)` that applies the same rule
  in SQL. Add a test on real Postgres that seeds cases and referrals, runs the migration's SQL, and compares with the
  Java rule for every case.
- The backfill must respect V49's fence trigger: it updates `deedpoll_deedpoll` rows, and a fenced case refuses an
  UPDATE at commit. Exclude fenced cases from the backfill with `DeletionFenceSql`'s predicate. A fenced case is gone
  to every reader, so its value does not matter. Prove the migration commits on a database holding a fenced case.
- The previews migrate AAT's database: the migration must be additive, and must be right first time.
- Map it on `DeedPoll` (insertable and updatable through the repository's write method only, as `currentReferralState`
  is). Add `DeedPollSchema`/health and the migration-order tests as needed.

### Keeping it true

- Add `refreshPublicationDirection(deedPollId)` beside `refreshCurrentReferralState`, recomputing from
  `referrals.findBy…(deedPollId)` and writing through one repository method. Call it at the tail of every transition
  that can change the answer: decide, revise, withdraw direction, close, and any path that deletes or rewrites a
  directed referral.
- **Simplest safe choice: call it wherever `refreshCurrentReferralState` is called**, so a new transition cannot forget
  one of the two. Do that unless a caller provably cannot change it, and say so in a comment.
- The bulk unassign touches only `Claimed` referrals with no direction, so it cannot change the answer. Document that
  rather than adding a bulk write.
- Never push the value from what the caller just did. Recompute from truth, per the `CLAUDE.md` rule.

### Publishing it

- It is declared in all four places: a `DeedPollFields` reader (readable; queryable as a boolean if that is no extra
  risk, so a saved query can find these cases; not writable), plus `CaseDetailResponse`, `SavedCaseResponse` and the
  `CaseResponseFields` fixture.
- It is also added to `CaseSummaryResponse`, because the ready list returns summaries. The OpenAPI description says
  what it means and that it reflects api's latest directed referral, not the case's `publishToLondonGazette`.
- Pin the published schema in the existing OpenAPI tests.

### Not changed

- `publishToLondonGazette` and the Gazette ready filter: nothing excludes or reorders a flagged case. The flag informs
  the person reviewing; it gates nothing (Steve, #434).
- The referral endpoints' responses, the queue and Master emails.

## Validation Commands

Run from this repository root, **in the foreground**, never two Gradle builds at once. They must be green after every
task. Baseline: master `dffe474`, whose Jenkins master build was green on 2026-12-02.

```bash
export TESTCONTAINERS_RYUK_DISABLED=true JAVA_TOOL_OPTIONS=-XX:UseSVE=0
flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

`checkstyle.sh` must report OK: lines over 120 characters fail it. The final gate forces the tests
(`./gradlew test --rerun integration --rerun`) and records counts from the XML.

## Implementation Steps

### Task 1: The rule

- [x] Write the pure rule and its unit tests, as above.

### Task 2: Column, migration and backfill

- [x] Add the migration (next free V), the entity mapping and the repository write. (V54; `DeedPollColumnsTest` carries a temporary exemption that Task 4 removes.)
- [x] Postgres tests:
  - the backfill matches the Java rule over a seeded set of cases;
  - a fenced case does not block the migration;
  - the migration-order and schema tests pass.

### Task 3: Keep it true

- [x] Add `refreshPublicationDirection` and call it beside every `refreshCurrentReferralState`.
- [x] Service and controller tests through the full context (`PublicationDirectionFlagTest` drives the service on Postgres; the flag is not on any response until Task 4, so the HTTP-level assertion is Task 4's):
  - decide Approved with Yes → true;
  - revise to Rejected → false;
  - revise back to Approved with Yes → true;
  - withdraw the direction → false;
  - close → stays true;
  - a later referral directed with No → false.

### Task 4: Publish and document

- [x] Declare it in the four places plus `CaseSummaryResponse`, with the OpenAPI description, and pin it in the tests.
  Include a test that the ready list (`filter=readyForPublication`) returns it.
- [x] Update `CLAUDE.md` (the read-model bullet names the third read-model).
- [x] Write the PR body: the admin follow-up, and the deploy note that the preview migrates AAT's database. (`.ralphex/PR-BODY-gazette-direction-flag.md`)

## Success criteria

- Every case summary, including the Gazette ready list's, carries a boolean that is true exactly when the latest
  directed live referral asked for changes to the standard publication. It stays true through every referral write,
  and existing cases are backfilled.
- No change to which cases are ready or how they are ordered.
- All the validation commands are green, and checkstyle is OK.
