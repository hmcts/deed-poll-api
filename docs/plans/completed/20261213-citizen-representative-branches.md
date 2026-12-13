# Plan: a legal representative's, or a helper's, online application becomes a case (citizen phase 1 of the other branches)

## Overview

Online submit accepts only an adult changing their own name. `CitizenApplicationMapper.ownName` refuses the other two
`/ajyourself` answers ("legal representative changing a client's name" and "on behalf of someone who is unable to
complete the form"), so web routes those branches to pages that do not exist (process map DE-1, DE-2). Steve has
decided (2026-12-13) that these branches are in scope and are built now, in two phases: **phase 1 is these two adult
branches (this plan and its web twin); phase 2 is the minor journey.**

This plan makes the api accept them: it maps the representative's details ("Your details", `/legalrepresentative`)
onto the case's existing `representative*` columns, and it accepts the on-behalf consent-letter field as an answer
it does not store, like the supporting documents.

It also closes the gap that let a citizen pay for a draft submit would then refuse: **payment start now runs the same
mapping and refuses with 400 before anything is created at GOV.UK Pay.**

**This plan merges and deploys before the web plan** (`deed-poll-web docs/plans/20261213-representative-branches.md`).
Until web routes the branches nothing reaches the new mapping, so this is safe to ship alone. The other order is not
safe: web would let an applicant pay for an application this api then refuses.

## Context

| What | Where |
|---|---|
| The mapping | `src/main/java/uk/gov/hmcts/reform/deedpoll/domain/citizen/CitizenApplicationMapper.java` (`toPatch`, `ownName`, `address`, `JOURNEY_FIELD`), its specification `CitizenAnswerMapping.java`, and `docs/CITIZEN-ANSWER-MAPPING.md` |
| The pinned journey fields | `src/test/resources/citizen-journey/citizen-journey-fields.json`, checked against `CitizenAnswerMapping.entries()` by `CitizenApplicationMapperTest` (around line 273) |
| Tests | `src/test/java/uk/gov/hmcts/reform/deedpoll/domain/citizen/CitizenApplicationMapperTest.java`, the submit controller test beside `CitizenSubmitService` |
| Submit | `domain/citizen/CitizenSubmitService.java:155` (calls `toPatch`, maps refusals with `journeyField`) |
| Payment start | `domain/citizen/CitizenPaymentService.java` `start(CitizenCaller, UUID)`; `api/citizen/controller/CitizenPaymentController.java` |
| Case columns that already exist | `entity/DeedPoll.java`: `representativeName`, `representativeEmail`, `representativeAddress1`, `representativeAddress2`, `representativeTownCity`, `representativePostcode` (also `representativeTelephone`, `representativeBuildingNoName`, `representativeCompany`, which this plan does not write). **No migration is needed** |
| The journey's field names and rules | deed-poll-web `.business_context/MoJ_forms/journey-map.md` §4.3, §4.4 (`/consentlettertolodgeonbehalfofanadult`, `/legalrepresentative`), and `libs/deed-poll-journey/src/journey/page-definition.ts` `ADDRESS_PARTS`. Read them with `git -C /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/deed-poll-web show origin/master:<path>` |
| Docs | `docs/CITIZEN-SUBMIT.md`, `docs/CITIZEN-PAYMENT.md`, `CLAUDE.md` (citizen section) |

Read `CLAUDE.md` first.

## Decisions (implement these, do not revisit)

1. **Three `/ajyourself` answers are accepted**, by their exact captured text:
   `Yes, I am changing my own name` (exists as `OWN_NAME`),
   `No, I am a legal representative changing a client's name`,
   `No, I am completing this form on behalf of someone else, who is unable to complete the form`.
   Anything else is refused as today. The answer itself stays not stored (`NOT_STORED`): no case column records the
   branch, and this plan adds none.
2. **On both non-own-name branches the three "Your details" answers are required**:
   - `legalrepresentative_text_1` → `representativeName`: required, trimmed, at most 100 characters.
   - `legalrepresentative_email_1` → `representativeEmail`: required, trimmed, at most 256 characters, the same email
     rule as `submittersemailaddress_email_1` (reuse the existing check; do not write a second one).
   - `legalrepresentative_address_1` → `representativeAddress1`, `representativeAddress2`, `representativeTownCity`,
     `representativePostcode`: **exactly the applicant address rule** (same parts, same limits, same joining of
     line two, county and a non-home-nation country into `…Address2`). Generalise `address()` to take the journey
     field and the column prefix; do not copy it.
3. **On the own-name branch any of those three answers is refused** with "This answer is not part of this application".
   Web sends only on-route answers and clears abandoned ones, so this is never seen by a real applicant; it stops a
   stale representative being filed on an own-name case.
4. **`consentlettertolodgeonbehalfofanadult_multiupload_1` is a known answer that is not stored**, worded like
   `ajuploadsupporting_multiupload_1` (drafts hold no documents; forwarding documents is a separate plan, DE-4). The api
   does not require it: it never sees uploads.
5. **Everything else is unchanged on these branches.** The applicant's own name, address, marital status, nationality
   and citizenship are the client's (the person whose name changes). `submittersemailaddress_email_1` still becomes
   `applicantEmail` and still receives the confirmation email (Steve: the confirmation goes to the submitter).
   `contacttelephonenumber_number_1` still becomes `applicantTelephone`. Same fee for every application (Steve).
6. **Payment start refuses a draft that would not become a case.** At the start of `CitizenPaymentService.start`,
   after the draft is found and owned and before any payment row is claimed or GOV.UK Pay is called, run
   `CitizenApplicationMapper.toPatch` on the draft's answers and citizenship (the received date is irrelevant to
   whether it maps; use today in London as submit does). A refusal is the same 400 body submit returns
   (`{error, errors:[{field,message}]}`, journey field names only, never values) and writes nothing. A draft whose
   payment already succeeded is **not** refused by this check (its return route must still submit or report
   problem as today): run the check only on the path that would create a payment.
7. **`JOURNEY_FIELD` gains the representative columns**, so a `DeedPollSchemas.parseCreate` refusal of one names
   `legalrepresentative_*`, not `answers`.
8. **The pinned fields file gains the four new field names**, with `source` saying they come from the web plan
   `docs/plans/20261213-representative-branches.md` (not yet on web master). Do not regenerate it from web.

## Out of scope

The minor journey (phase 2). Forwarding uploaded documents (DE-4; its own plan). The dashboard. A column for which
branch an application came from, or for a representative's telephone or company. Any web change. Any chart change.

## Development Approach

- One task at a time, in order. Commit after each.
- Run builds in the **foreground**, one command at a time; `flock /tmp/sonar-full-suite.lock` around Gradle. Never run
  a build or test in the background, never two at once.
- Tests beside the code. Never put an answer value in an error, a log line or a test name.

## Validation Commands

Run from this repository root, in the foreground, one at a time. They must be green after every task.

```bash
flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

`checkstyle.sh` must print `checkstyle: OK`.

## Implementation Steps

### Task 1: Map the representative branches
- [x] `CitizenAnswerMapping.java`: entries for `legalrepresentative_text_1`, `legalrepresentative_email_1`,
  `legalrepresentative_address_1`, `consentlettertolodgeonbehalfofanadult_multiupload_1`; reword the
  `ajyourself_radios_1` rule (decisions 1 to 4).
- [x] `citizen-journey-fields.json`: the four names (decision 8).
- [x] `CitizenApplicationMapper.java`: the three accepted answers, the required "Your details" answers on the two
  branches, the refusal on own-name, `address()` generalised, `JOURNEY_FIELD` (decisions 1 to 3, 7).
- [x] `CitizenApplicationMapperTest.java`: a legal-rep draft and an on-behalf draft each map to the representative
  columns with the applicant columns unchanged; each "Your details" answer missing, too long and (email) malformed
  is refused by its field name; a representative answer on an own-name draft is refused; an unknown `/ajyourself`
  answer is still refused; the consent-letter field is accepted and stores nothing.
- [x] The submit controller test: a legal-rep draft with a stand-in payment is submitted (201) and the case holds the
  representative's name.

### Task 2: Refuse at payment start
- [x] `CitizenPaymentService.start`: the mapping check (decision 6).
- [x] `CitizenPaymentController` and the OpenAPI annotations: the 400 is published on `POST
  /citizen/applications/{id}/payment` with the same schema submit's 400 uses.
- [x] Tests: an unmappable draft gets 400 naming fields, and no payment row exists and the GOV.UK Pay client was never
  called; a mappable draft starts as before; a draft whose payment already succeeded is answered as before even if
  its answers no longer map.

### Task 3: Docs
- [x] `docs/CITIZEN-ANSWER-MAPPING.md` (the four rows, the reworded `/ajyourself` row), `docs/CITIZEN-SUBMIT.md` (the
  branches accepted), `docs/CITIZEN-PAYMENT.md` (the 400 and why), `CLAUDE.md` where it says only own-name is
  accepted. Say in the PR body that web's plan depends on this being deployed first. (The mapping rows landed with
  Task 1. CLAUDE.md never said own-name only, so it gained a bullet in each citizen section. No PR is opened by this
  loop: whoever opens it must say web's `docs/plans/20261213-representative-branches.md` waits for this deploy.)

## Success criteria

- A legal-rep or on-behalf draft, paid, becomes one case with the representative's name, email and address in the
  `representative*` columns, and the confirmation is queued to the submitter's email.
- An own-name draft behaves exactly as before.
- A draft that would be refused at submit is refused at payment start, before any payment exists.
- Every validation command green.
