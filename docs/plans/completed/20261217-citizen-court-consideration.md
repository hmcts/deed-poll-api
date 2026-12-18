# Plan: the citizen tells the court what it should consider (api half)

## Overview

Business feedback: an online applicant needs a way to tell the court about something that would make a caseworker
refer the application to a Master — chiefly a request that the change of name is not published in The Gazette.
Today the only route is a line in web's supporting-documents guidance ("if you think publishing … will put you in
danger you should include a request for your details not to be published"), and the minor journey plan
(`docs/plans/completed/20261214-citizen-minor-journey.md`, decision 4) kept it as guidance only. **Steve replaced that
decision on 2026-12-17**: the journey asks a question.

Web (its own plan, in parallel) adds two pages to section 5 of both routes, after `/ajuploadsupporting` and before
`/ajconsent`:

1. `/courtconsideration` — "Is there anything you want the court to consider?": checkboxes, with an exclusive "No,
   there is nothing else", and a text area revealed (and required) when any reason is ticked.
2. `/courtconsiderationdocuments` — an optional upload, shown only when a reason is ticked.

This plan makes the api accept, validate and store those answers on the case, adds the fourth evidence field and its
new document type, and publishes the answers on the staff case detail so admin (its own later plan) can show them and
pre-fill a referral. **Nothing is decided for the caseworker** (Steve 2026-12-17, "flag only"): no referral is raised,
`referToMasterChoice` and the Gazette fields are untouched.

**Deploy order: this api first, then web.** Until web ships, no draft carries the new answers, and the api must keep
accepting such drafts (decision 4).

Every decision below was settled by Steve on 2026-12-17.

## Context (read these before changing anything)

| What | Where |
|---|---|
| Binding rules | `CLAUDE.md`, read in full first. Especially: "Citizen submit turns a paid draft into a case", "A draft holds the citizen's evidence as owned stages", "Never edit a committed Flyway migration", "A new write path must call `AuditTrail`", "A new case column has to be declared in four places", "The judicial application view is narrow by decision of 2026-10-27" |
| The precedent plans | `docs/plans/completed/20261214-citizen-minor-journey.md` (new journey fields, the third evidence field, V67) and `docs/plans/completed/20261214-citizen-5a-api-evidence-uploads.md` (evidence, the queue, V66) |
| The mapping and its specification | `domain/citizen/CitizenApplicationMapper.java`, `domain/citizen/CitizenAnswerMapping.java`, `docs/CITIZEN-ANSWER-MAPPING.md` |
| The pinned journey fields | `src/test/resources/citizen-journey/citizen-journey-fields.json`, held by `CitizenApplicationMapperTest.theMappingTableIsPinnedToTheJourneyAndTheDocument` (its `source` must still contain `2022503831c4`; extend the sentence as the minor plan did) |
| The completeness and evidence check | `domain/citizen/CitizenApplicationCheck.java`, called by `CitizenSubmitService` and `CitizenPaymentService.start` |
| Evidence | `domain/staging/EvidenceField.java`, `repository/CitizenEvidenceRepository.java` (`queue`'s `CASE field` names fields by hand), `domain/citizen/CitizenDocumentService.field`, `config/OpenAPIWriteBodies.java` (the field enum), `api/citizen/controller/CitizenDocumentController.java` (the description naming the fields), V66/V67 (`deedpoll_ownedstage_field_check`) |
| Document types | `V39`, `V47` (how fixed UUIDv5 ids are made, and the namespace), V66 (the adult consent letter's seed: `INSERT … WHERE NOT EXISTS … ON CONFLICT ("id") DO NOTHING`) |
| Case columns | `domain/deedpoll/DeedPollFields.java`, `DeedPollSchemas.java` (`NARRATIVE_MAX_LENGTH`, `lineBreaksCountOnce`), `api/caseworker/dto/CaseDetailResponse.java` (`readOnlyFields`), `SavedCaseResponse.java`, the `CaseResponseFields` test fixture, `DeedPollColumnsTest`, `domain/deedpoll/OnlineCaseFields.java` and `DeedPollService.update` (the read-only `feeReference` precedent, ADR-0015) |
| Referral reasons | `domain/referrals/ReferralReason.java` (the stored names `NonPublication`, `DomesticAbuse`, `SeparatedOrEstranged`, `DeclarantRequirementsNotMet`, `Other`) |
| The judicial view (must not change) | `JudicialApplicationView`, `JudicialApplicationViewTest` |
| Docs | `docs/CITIZEN-ANSWER-MAPPING.md`, `docs/CITIZEN-SUBMIT.md`, `docs/CITIZEN-DOCUMENTS.md`, `CLAUDE.md` |

Web's twin plan (written in parallel; look under the workspace's `.context/deed-poll-plans/` and web's `docs/plans/`)
must agree with this one on every field name, value and refusal.

## Decisions (implement these, do not revisit)

1. **Three new journey fields**, on both routes (adult and minor):

   | Field | Shape | Meaning |
   |---|---|---|
   | `courtconsideration_checkboxes_1` | a list of text values | what the court should consider |
   | `courtconsideration_textarea_1` | text | "Tell us more" |
   | `courtconsiderationdocuments_multiupload_1` | the upload list, as the other `_multiupload_1` answers | evidence for the request |

   The checkbox **values are codes, not sentences**: exactly `NonPublication`, `DomesticAbuse`,
   `SeparatedOrEstranged`, `DeclarantRequirementsNotMet`, `Other` (each the name of the `ReferralReason` member it
   stands for, so admin can pre-select the reason from it) and `None` (the exclusive "No, there is nothing else").
   The wording is web's; the api never stores or checks a label.

2. **Validation at submit and at payment start** (through `CitizenApplicationCheck`, so both refuse alike; messages
   name the field, never echo an answer):
   - `courtconsideration_checkboxes_1` present: a non-empty list, every value one of the six codes ("This answer is
     not one of the choices"), no value twice, and `None` only on its own ("'No, there is nothing else' cannot be
     selected with another answer"). An empty list is "This answer is required".
   - With any reason ticked, `courtconsideration_textarea_1` is required: trimmed, 1 to **1,000** characters, line
     breaks counting once (the `lineBreaksCountOnce` rule `DeedPollSchemas` already has), so a CRLF from a browser does
     not count twice. Missing or blank is "This answer is required"; too long is "This answer must be 1,000
     characters or fewer". 1,000 is the referral notes cap (`ReferralSchemas.MAX_NOTES_LENGTH`), so the citizen's
     words always fit a referral's notes whole (Steve 2026-12-17).
   - With `None`, `courtconsideration_textarea_1` (unless blank) is refused "This answer is not part of this
     application", as phase 1's branch rule refuses off-route answers. Web never sends one.
   - `courtconsiderationdocuments_multiupload_1` is accepted on any draft and stores nothing, exactly as the other
     three upload answers (its list is never read).

3. **Storage: two new case columns, written only by the citizen submit** (next free V-number, taken when the migration
   is written; never reserve one):
   - `citizenConsiderations` — `varchar(32)[]` (or the array type the schema's other enum-name lists use), NULL by
     default. The submit writes the ticked codes in the order of decision 1's list, **without `None`**: `None` is
     stored as the **empty array** `{}`. So NULL means "never asked" (staff-created cases, and online cases submitted
     before web asks), `{}` means "asked, and nothing to consider", and a non-empty array is the reasons. A CHECK keeps
     every element one of the five reason codes.
   - `citizenConsiderationDetails` — `text`, NULL unless a reason was ticked; at most 1,000 characters (the same count
     as decision 2). A CHECK: details NULL when the array is NULL or empty.
   - Declared in the four places CLAUDE.md names: **readable** (`DeedPollFields`) on `CaseDetailResponse` and
     `SavedCaseResponse` and the `CaseResponseFields` fixture, **not queryable**, **not sortable**, on no summary or list.
   - **Staff cannot write them**: a caseworker create (`POST /caseworker/cases`) or PATCH naming either is a 400 on that
     field, and both are always in the case detail's `readOnlyFields`. Use `OnlineCaseFields`/`DeedPollService.update`'s
     read-only mechanism or the narrowest equivalent; the citizen submit's own patch is the only writer.
   - `CASE_CREATED`'s value rows hold them as any field's value (case data, disposed with the case). No other audit
     row, log line, error or note may contain the details text or the codes' meaning beyond field names.

4. **A draft without the answer still submits** (deploy order). `courtconsideration_checkboxes_1` absent: the case
   gets NULL in both columns, and any `courtconsideration_textarea_1` without it is refused "This answer is not part of
   this application". Web makes the question required on its side; tightening the api to require it is a later,
   separate change once web has shipped and no draft in flight predates it. Record that follow-up in the docs.

5. **The fourth evidence field**: `EvidenceField` gains
   `COURT_CONSIDERATION("courtconsiderationdocuments_multiupload_1", "052f5cf9-2a97-50d6-b868-26956c12dfdf")`, filed
   under a **new document type "Evidence for a request to the court"**, seeded by the same migration with that fixed
   id (UUIDv5 in V47's URL namespace: `uuid.uuid5(uuid.NAMESPACE_URL,
   "https://github.com/hmcts/deed-poll-api/supporting-document-type/Evidence for a request to the court")`), any case
   type and marital status, by V66's idempotent `INSERT … WHERE NOT EXISTS … ON CONFLICT DO NOTHING`. The migration also
   widens `deedpoll_ownedstage_field_check` to the four names (V67's pattern) and states its rollback. Every place that
   names evidence fields by hand (`CitizenEvidenceRepository.queue`'s `CASE`, the controller description, the OpenAPI
   enum via `EvidenceField.values()`, `CitizenDocumentService.field`) gains it. The 5a limits apply unchanged (10 per
   field, 20 and 140 MB per draft): the new field counts toward the draft's totals.
   - **Never required.** `CitizenApplicationCheck.requiredEvidence` does not change. Held files on this field are
     queued at submit like any other live file, including when `None` was ticked (5a's rule: held but unrequired
     evidence is not refused). Web drops them when the citizen changes the answer to `None`.

6. **Unchanged on purpose**: no referral is raised and `referToMasterChoice`, `referralNotes`, `publishToLondonGazette`,
   `gazettePublication`, `gazetteDetails` and `urgency` are not set from these answers (Steve, "flag only"). The
   **judicial view does not gain them** (`JudicialApplicationView` is the business's narrow choice): the citizen's
   words reach a Master through the caseworker's referral notes, and the documents through the case's readable
   documents, which the judicial view already serves. Nothing is projected to CCD and the CCD definition does not
   change. The Gazette, MI, the dashboard and the confirmation email do not change.

## Constraints

- **Run Gradle in the foreground only, never in the background**, with a 600000 ms timeout, one command at a time,
  under `flock /tmp/sonar-full-suite.lock`. Before starting one, check `pgrep -f 'gradlew|GradleWorkerMain'` and wait if
  another build is running. If a build outlives the cap, stop and record it; never start a second.
- **Never edit a committed Flyway migration**, never edit a V-file once its preview has deployed (an api preview migrates
  AAT's database), and take the next free V-number only when the migration is written.
- No live CCD, CDAM, IDAM or payment calls in any test: WireMock and the existing stubs only.
- No citizen DTO may depend on a caseworker one (`NamespaceSeparationSecurityTest`).
- Never edit `src/test/resources/reference/`.
- Never put an answer value in an error, a log line or a test name. Test data is synthetic.
- A container or Testcontainers timeout is an environment failure: re-run once, then record it rather than changing
  tests.
- If a validation command is red on the untouched base, stop and record it; do not fix unrelated failures.

## Development Approach

- One task at a time, in order. Commit after each, with a message naming it.
- Tests first for every rule. Postgres-backed tests for the migration's CHECKs, the seed and the queue statement.

## Validation Commands

Run from this repository root, in the foreground, one at a time. They must be green after every task.

```bash
JAVA_TOOL_OPTIONS=-XX:UseSVE=0 TESTCONTAINERS_RYUK_DISABLED=true flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

`checkstyle.sh` must print `checkstyle: OK`. In a fresh worktree run `./gradlew writeCheckstyleConfig` once first.

## Implementation Steps

### Task 1: Migration, columns and the document type
- [x] The migration (decisions 3 and 5): the two columns with their CHECKs, the seeded type, the widened stage CHECK,
  and its rollback note.
- [x] The columns in the four places, readable only; staff create and PATCH refuse them; both always in
  `readOnlyFields`.
- [x] Tests: the CHECKs against Postgres (an unknown code, details with an empty array, details over the cap), the seed
  is idempotent and has the fixed id, `DeedPollColumnsTest`, the staff refusals, and that the judicial view is unchanged.

### Task 2: The answers, the mapping and the check
- [x] Decisions 1, 2 and 4 in `CitizenAnswerMapping`, the mapper and `CitizenApplicationCheck`; the pinned field list
  and `docs/CITIZEN-ANSWER-MAPPING.md`.
- [x] Tests: each refusal on both routes, at submit and at payment start; `None` stores `{}`; reasons store in
  decision 1's order; the details' line-break count at exactly 1,000 and 1,001; a draft without the answer submits
  with NULLs; the case detail shows both fields.

### Task 3: The fourth evidence field
- [x] Decision 5 in `EvidenceField` and every place that names fields by hand.
- [x] Tests: upload, list and remove on the new field; it counts toward the draft's limits; it is queued at submit and
  attached under the new type; it is not required; a stage on it passes the widened CHECK.

### Task 4: Docs
- [x] `docs/CITIZEN-ANSWER-MAPPING.md`, `docs/CITIZEN-SUBMIT.md`, `docs/CITIZEN-DOCUMENTS.md` and `CLAUDE.md`: the
  question, the two columns and what NULL, `{}` and a list mean, the fourth field and type, decision 6's "unchanged on
  purpose", and the follow-up of decision 4 (require the answer once web has shipped).

## Success criteria

- A citizen's answer reaches the case as decision 3 states, readable by staff and by nothing else, and its evidence is
  attached under "Evidence for a request to the court".
- A draft from today's web still submits.
- Every validation command green.
