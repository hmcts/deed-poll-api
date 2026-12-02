# Plan: a Rejected direction takes no Gazette answer — API

## Overview

Status: implemented.

A Master's direction is a decision (`Approved` or `Rejected`), optional directions or reasons, and the answer to "Are
there any changes to the standard publications in the Gazette?" (`changesToStandardPublication`).
`ReferralSchemas.parseDirection` requires that answer whatever the decision.

Steve found the bug on 2026-12-01 and decided the fix on 2026-12-02. **On `Rejected` the Gazette question must not be
validated**, because the applicant is first contacted with the Master's decision and asked whether they wish to
proceed. A publication answer then means nothing.

Steve's decisions (2026-12-02):

1. The decisions stay `Approved` / `Rejected`.
2. On `Rejected` the Gazette answer is **not required**. Any answer sent with it is **discarded and stored as null**,
   so nobody acts on a publication answer for a rejected application.
3. The directions or reasons text stays **optional** on a rejection, as it is today. On `Approved`, nothing changes:
   the answer is required, and the directions are required when the answer is Yes.

The companion admin plan, for the Master's form, comes after this merges, because admin copies api's spec.

## Context

Planning baseline: API `d00b8d5` (master including #183). Fetch and record the execution SHA. Read `CLAUDE.md` in full,
especially the bullets on the directing judge revising or withdrawing, and on "changes to the standard publication".

Read first (relative to `src/main/java/uk/gov/hmcts/reform/deedpoll/`):

- `domain/referrals/ReferralSchemas.java`: `parseDirection`, `gazette`, `decision`, and the Javadoc that says the
  answer is required "of their own accord".
- `domain/referrals/DirectionInput.java`: `boolean changesToStandardPublication`, which becomes nullable.
- `domain/referrals/ReferralService.java`: direct (around lines 740–750) and revise (around 820–830) set the answer
  and audit it with `AuditValue.of`. Withdraw clears it.
- `domain/referrals/ReferralNotes.java`: the case note written for a direction. Check how it words the Gazette answer,
  so that a null answer on a rejection is not written as "No".
- `api/judicial/dto/JudicialDirectionRequest.java` and `config/OpenAPIWriteBodies.java` (around line 860): the
  published contract says the answer is required. That becomes "required when `decision` is `Approved`; ignored and
  stored as null when `Rejected`".
- `entity/Referral.java`: the column is already a nullable `Boolean` (V41), so **no Flyway migration**.
- Tests: `ReferralSchemasTest` and the judicial direction controller and service tests for direct and revise, the
  OpenAPI tests for the write body, and the `ReferralNotes` tests.
- Consumers of a null answer, which must keep reading it as unanswered rather than "No": MI's referral outcomes
  (`domain/mi`, which counts decisions) and admin (#434's direction notice already shows null as "Not recorded", with
  no warning).

## Development Approach

- `parseDirection`:
  - Read the decision first. If it is `Rejected`, do not call the required check for the Gazette answer, do not
    validate an answer that was sent, and do not apply the "directions required when changes" rule. The result's
    `changesToStandardPublication` is null.
  - If the decision is absent or invalid, keep today's behaviour of reporting every failure at once, including a
    missing Gazette answer. Without a valid decision we cannot know the answer is not needed.
  - The bounds on the directions text still apply on a rejection.
- `DirectionInput.changesToStandardPublication` becomes `Boolean`, null only for `Rejected`. Update the Javadoc.
- Direct and revise store null on a rejection and audit the change, including revising an `Approved` + Yes direction
  to `Rejected` (old value true, new value null).
- Revise from `Rejected` to `Approved` requires the answer again, through the same parser.
- `ReferralNotes`: a rejection's note says nothing about the Gazette. It must never say "No changes".
- OpenAPI: describe the answer as required when `decision` is `Approved`, and ignored and stored as null when
  `Rejected`. Drop it from the schema's `required` list only if that is the honest way to express it. Keep the boolean
  type, and pin the published shape in the existing OpenAPI tests.
- No change to the referral states, the queue, the window cap, Master emails or the Gazette ready list.

## Validation Commands

Run from this repository root, **in the foreground**, never two Gradle builds at once. They must be green after every
task. Baseline: master `d00b8d5`, whose Jenkins master build was green on 2026-12-01.

```bash
export TESTCONTAINERS_RYUK_DISABLED=true JAVA_TOOL_OPTIONS=-XX:UseSVE=0
flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

The final gate forces the tests (`./gradlew test --rerun integration --rerun`) and records counts from the XML.

## Implementation Steps

### Task 1: The rule

- [x] `parseDirection` and `DirectionInput`, as above.
- [x] `ReferralSchemasTest` cases:
  - Rejected with no answer is accepted, with null;
  - Rejected with true or false is accepted, with null;
  - Rejected with long directions is still bounded;
  - Rejected with no directions is accepted;
  - Approved with no answer is refused as today;
  - Approved with Yes and no directions is refused as today;
  - a missing or invalid decision still reports a missing answer.

### Task 2: Direct, revise, notes and audit

- [x] Store null on a rejection for both direct and revise, with correct audit old and new values.
- [x] Revising Rejected to Approved needs an answer. Revising Approved Yes to Rejected clears it.
- [x] The note for a rejection names no Gazette answer.
- [x] Controller tests through the full context for `POST` and `PUT …/direction`.

### Task 3: Contract and documentation

- [x] Update the OpenAPI description and required list, and pin them in the tests.
- [x] Update the `CLAUDE.md` bullet on "changes to the standard publication".
- [ ] Write the PR body (skipped - no PR requested here; admin follow-up: the form's conditional reveal and a spec refresh).

## Success criteria

- A Master can record or revise a `Rejected` direction without answering the Gazette question. The stored answer is
  null, and no note or page reads it as "No".
- `Approved` behaves exactly as before.
- No migration. All the validation commands are green.
