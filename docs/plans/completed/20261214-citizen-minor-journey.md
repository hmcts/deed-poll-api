# Plan: a parent's online application for a minor becomes a case (citizen phase 2, api half)

## Overview

Online submit refuses `journeytype_radios_1 = Minor` ("the minor journey is not built",
`CitizenApplicationMapper.journeyType`), so web routes `/parentsdetails` to a page that does not exist (process map
DE-1). Phase 1 (plan 20261213, the two adult branches) is merged. Steve decided on 2026-12-13 that phase 2 is the
minor journey, and settled its open questions on 2026-12-14 (decisions below).

This plan makes the api accept a minor's application. It maps the parent's details and the minor's answers onto the
case's existing columns: the names, `parents`, the minor's date of birth and age, and the applicant address and
contact columns. It refuses what must never become a case: a married minor, a subject aged 18 or over, and a date of
birth in the future. It also adds a third upload field, the minor's consent letter, which is required when the minor
is 16 or 17.

**This plan merges and deploys before web's twin** (deed-poll-web's minor journey plan, written in parallel with the
same decisions). The api refuses an answer key it does not know (`answers.<name>`), so web must not send a minor's
answers until this is deployed. Until web routes the minor branch nothing reaches the new mapping, so this is safe to
ship alone.

## Context (read these before changing anything)

| What | Where |
|---|---|
| Binding rules | `CLAUDE.md`, read in full first. Especially: "Citizen submit turns a paid draft into a case", "A draft holds the citizen's evidence as owned stages", "Never edit a committed Flyway migration", "A new write path must call `AuditTrail`", "A new case column has to be declared in four places", "A deed is generated once per *case*" |
| The mapping | `src/main/java/uk/gov/hmcts/reform/deedpoll/domain/citizen/CitizenApplicationMapper.java` (`toPatch`, `journeyType`, `whoseName`, `text`, `bounded`, `address`, `declaration`, `JOURNEY_FIELD`, `journeyField`) and its specification `CitizenAnswerMapping.java` |
| The pinned journey fields | `src/test/resources/citizen-journey/citizen-journey-fields.json`, held to `CitizenAnswerMapping.entries()` and to `docs/CITIZEN-ANSWER-MAPPING.md` by `CitizenApplicationMapperTest.theMappingTableIsPinnedToTheJourneyAndTheDocument` (set equality, order not pinned; the `source` must still contain `2022503831c4`) |
| The completeness and evidence check | `domain/citizen/CitizenApplicationCheck.java` (`patchOf`, `requiredEvidence`, `requireEvidence`), called by `CitizenSubmitService.submit` (line ~129) and `persist`, and by `CitizenPaymentService.start` (line ~174) |
| Per-type case rules | `domain/deedpoll/DeedPollValidation.java`: Minor requires `inPerson`, `maritalStatus`, `ageOfMinor`, `ageOfMinorMonths`, `parents`, `urgency`, `nationality`, `nationalitySection`; `minorDateOfBirth` is visible, not required. `applyCreateDefaults` (DefaultMinorDeedPolltoSingle) sets `Single` only at create, **after** `CitizenApplicationCheck` has validated, so the mapper must set it itself |
| Case schema | `domain/deedpoll/DeedPollSchemas.java` (`ageOfMinor`/`ageOfMinorMonths` INT, `minorDateOfBirth` ISO date string, `parents` text). `DeedPollPatch.of` silently drops any name `DeedPollFields` cannot write, which includes the citizen-journey parent block (`parentRelationship`, `parentAddress1/2`, `parentTownCity`, `parentPostcode`, `parentCountry`, `secondParentName`, `secondParentRelationship`): see the exemption list in `DeedPollColumnsTest` |
| Evidence | `domain/staging/EvidenceField.java` (the one field-to-type mapping), `repository/CitizenEvidenceRepository.java` (`heldFields`, and `queue`, whose `CASE field` names the two fields by hand), `domain/citizen/CitizenDocumentService.field`, `config/OpenAPIWriteBodies.java` (~line 1024, the field enum from `EvidenceField.values()`), `api/citizen/controller/CitizenDocumentController.java` (~line 55, the description naming the two fields), `V66__citizen_evidence_staging.sql` (`deedpoll_ownedstage_field_check` holds exactly two names) |
| Document types | `V39__seed_supporting_document_types.sql`, `V47__more_supporting_document_types.sql` (seeds "Minors Consent Letter (16-17 years)", `84a9c547-5ea7-5413-b032-fca38c2113ba`), V66 (the adult consent letter, `6f0d2c1e-4b8a-5e37-9a51-3c2d7e8f9b40`) |
| The deed, Gazette, CCD | `domain/deeds/DeedField.java` (LOC022 binds the names, `nationality`, `nationalitySection(Other)`, `ageOfMinor`, `parents`; no address), `domain/deeds/DeedRouting.java`, `domain/gazette/GazetteColumn.java` (the minor sheet publishes the representative columns, never the applicant address), `ccd/` (nothing branches on Minor) |
| The dashboard | `repository/CitizenApplicationRepository.list` (~line 278: a draft's title reads `ajnewname_text_1..3` only), `docs/CITIZEN-DASHBOARD.md` |
| The confirmation | `domain/citizen/CitizenConfirmationTransactions.content` (`applicant_name` is the case's new name, sent to `applicantEmail`) |
| Tests to extend | `domain/citizen/CitizenApplicationMapperTest`, `api/citizen/controller/CitizenSubmitTestBase` (`completeAnswers`, `createDraft`, `holdFile`), `CitizenSubmitControllerTest`, `CitizenSubmitEvidenceTest`, `CitizenDocumentControllerTest`, `CitizenPaymentControllerTest`, `domain/citizen/CitizenPaymentServiceTest`, `CitizenDashboardListTest`, `domain/staging/DraftStagingTest`, `config/OpenAPICitizenSecurityTest` |
| Docs | `docs/CITIZEN-ANSWER-MAPPING.md`, `docs/CITIZEN-SUBMIT.md`, `docs/CITIZEN-DOCUMENTS.md`, `docs/CITIZEN-DASHBOARD.md`, `CLAUDE.md` |
| The templates for this plan | `docs/plans/completed/20261213-citizen-representative-branches.md` (branch-irrelevant answers, decision 3) and `docs/plans/completed/20261214-citizen-5a-api-evidence-uploads.md` (evidence, decisions 2, 6, 9) |

The journey spec lives in deed-poll-web. Read it with
`git -C /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/deed-poll-web show origin/master:<path>`
(this plan was written against web `314a714867ad` and api `9d3bdfcd1c67`, 2026-12-14):
- `.business_context/MoJ_forms/journey-map.md` §5 (Journey B, the minor page specs) and §6 (the shared tail).
- `.business_context/MoJ_forms/minor-journey-nationality-redesign.md` §3 (the nationality is the minor's).
- `libs/deed-poll-journey/src/journey/citizenship-derivation.ts`: every derivation reads
  `answers.minorsdateofbirthandstatus_date_1 ?? answers.dateofbirth_date_1`, a `{day, month, year}` composite,
  rejected unless all three are integers, the year is at least 1000 and the date is a real calendar date
  (`parseDateParts`).
- `libs/deed-poll-journey/src/journey/page-definition.ts` (`ADDRESS_PARTS`, `FIELD_BOUNDS`: text 100) and
  `pages/citizenshipsection.ts` (a minor goes on to `/onbehalfofminordeclaration`).
- `libs/deed-poll-journey/src/journey/check-answers.ts` `onRouteAnswers` and `src/payment/pay-for-application.ts`
  (`dropOffRouteAnswers`, `dropOffRouteFiles`): web removes an abandoned branch's answers and files from the draft
  before payment start, so an off-route answer at the api is a crafted request or a web bug.
- Web's minor journey plan, once written (look under the workspace's `.context/deed-poll-plans/` and web's
  `docs/plans/`). It must agree with this plan on every field name, the declaration sentence and what is refused.

## Decisions (implement these, do not revisit)

Settled by Steve on 2026-12-14:

1. **A married minor never becomes a case.** `/minorsmaritalstatus` = Yes is a web exit page ("apply as an adult").
   The api refuses a draft with `journeytype_radios_1 = Minor` and `minorsmaritalstatus_radios_1 = Yes` with 400 on
   `minorsmaritalstatus_radios_1` ("A minor who is or has been married or in a civil partnership must apply as an
   adult"). `No` becomes `maritalStatus = Single`. Missing is "This answer is required"; anything else is "This answer
   is not one of the choices".
2. **The minor's age comes from the date of birth only.** Web asks `minorsdateofbirthandstatus_date_1` alone; the
   captured age-in-years number (`minorsdateofbirthandstatus_number_1`) and the "Is the minor aged 16 or 17?" radio
   (`minorsdateofbirthandstatus_radios_1`) are **not built**, are not in `CitizenAnswerMapping`, and so are refused as
   "This answer is not part of the application" if sent. The api derives the age **as at the day received**
   (`received`, which `CitizenApplicationCheck` sets to today in `Europe/London`, the same day that becomes
   `dateReceived`):
   - `Period.between(dateOfBirth, received)`: its years are `ageOfMinor`, its months (0 to 11, the months past the
     last birthday) are `ageOfMinorMonths`, and the date itself is `minorDateOfBirth` (ISO `yyyy-MM-dd`).
   - A date after `received` is refused ("The date of birth must be in the past"; the day received itself is
     accepted, age 0). A date that makes the subject 18 or over on `received` is refused ("The minor must be under 18
     on the day the application is received"). Someone born on 29 February reaches 18 on 1 March in a common year, which
     is what `Period.between` gives; test it.
   - The date is parsed exactly as web's `parseDateParts`: an object with `day`, `month` and `year`, each text of
     1 to 4 digits (draft values are always text, `CitizenDraftSchemas`), year at least 1000, and a real calendar date
     (`LocalDate.of` throwing means refuse). Anything else is "Enter a real date of birth". Missing is "This answer is
     required".
   - **16 or 17 on `received` means the minor's consent letter is required** (decision 7).
3. **Nationality: the minor uses the adult's citizenship derivation**, fed by the minor's date of birth. Web shows
   `/ajnationality`, `/naturalisation`, `/placeofbirth`, `/parentstatusatbirth`, `/britishcitizen` and
   `/citizenshipsection` on the minor route, and **does not show `/dateofbirth`** (the derivation reads
   `minorsdateofbirthandstatus_date_1 ?? dateofbirth_date_1`, so the minor's date is the one used). The draft's
   citizenship record (`draft.citizenship`) is the minor's. The api maps `ajnationality_radios_1` and
   `citizenship.section` exactly as for adults; the citizenship inputs stay `NOT_STORED` on both routes, except
   `dateofbirth_date_1`, which is refused on the minor route (decision 9).
4. **A court order for a non-consenting parent and a Gazette non-publication request stay document guidance only**
   (the minor supporting-documents page). No new case field, column, question or validation.

Defaults (Steve's, stated as decisions):

5. **Every citizen minor is `DeedPollType.Minor`**, never `MinorTransgender` (privacy then defaults as for any non-admin
   create; staff change the type if needed). **Same single fee**: `CitizenPaymentService` has one fee and nothing in
   payment changes.
6. **The person with parental responsibility is the submitter and the contact.**
   - `parentsdetails_text_5` (forenames, required), `parentsdetails_text_6` (middle names, optional),
     `parentsdetails_text_4` (surname, required): trimmed, each at most 100 characters.
   - `parentsdetails_text_2` (relationship to the minor): required, trimmed, at most 100 characters, stored in
     **`parentRelationship`** (Steve 2026-12-14; see "The relationships are stored" below).
   - `parentsdetails_address_1` → `applicantAddress1`, `applicantAddress2`, `applicantTownCity`, `applicantPostcode`,
     by **exactly** the `applicantsaddress_address_1` rule (`address(answers, field, "applicant", …)`; do not copy it).
     The applicant columns are where correspondence and the deed are posted, and the minor Gazette sheet never
     publishes them (`GazetteColumn`, `minor = false`).
   - **The parent is also the case's representative** (Steve 2026-12-14): the minor Gazette sheet publishes the
     representative name and address and never the applicant's, so a minor's notice must carry the parent there.
     `representativeName` is the parent's full name (forenames, middle names, surname, blanks skipped, single spaces),
     and `parentsdetails_address_1` also fills the representative address columns (`representativeBuildingNoName`,
     `representativeAddress1`, `representativeAddress2`, `representativeTownCity`, `representativePostcode`) by the
     same rule phase 1 uses for `legalrepresentative_address_1` (`address(answers, field, "representative", …)`; do
     not copy it). `representativeCompany` stays empty. Phase 1's legal-representative mapping is the precedent for
     which representative columns a citizen case writes; check it and write the same set.
   - `submittersemailaddress_email_1` → `applicantEmail` (and the confirmation goes there) and
     `contacttelephonenumber_number_1` → `applicantTelephone`, unchanged: on the minor route these are the parent's.
   - `parentsdetails_radios_1`: `Yes` or `No`, required. On `Yes`, `additionalparentdetails_text_1` (forenames,
     required), `_text_2` (middle names, optional), `_text_3` (surname, required) and `_text_4` (relationship,
     required, stored in **`secondParentRelationship`**), each trimmed and at most 100 characters. The second parent's
     full name also goes to **`secondParentName`**. On `No`, any `additionalparentdetails_*` answer is
     refused ("This answer is not part of this application").
   - **`parents`** is the persons' full names (forenames, middle names, surname, blanks skipped, single spaces), the
     second joined with `" and "`: `"Jane Mary Smith"` or `"Jane Mary Smith and John Smith"`. Names only, because
     LOC022 prints `parents` under "Name(s) of person(s) with parental responsibility", and admin's own fixtures hold
     the same shape ("Jane and Paul Bloggs"). The relationships are not appended: they would print on the deed.
   - **The relationships are stored** (Steve 2026-12-14): `parentRelationship`, `secondParentRelationship` and
     `secondParentName` are made writable through `DeedPollPatch` by the repo's column change (the places
     `DeedPollColumnsTest` and CLAUDE.md name for adding a writable column: `DeedPollFields`, `DeedPollSchemas`, the
     exemption list, and wherever else that change touches), so nothing the citizen answered is lost. **Showing them
     to staff in the admin case view is a separate follow-up, out of scope here**: if exposing them on a staff read
     model is part of making them writable, do the api side only and list the admin change under "For decision".
     The other parent-block columns (`parentAddress1/2`, `parentTownCity`, `parentPostcode`, `parentCountry`) stay
     unwritten: the parent's address is on the applicant and representative columns.
7. **Required evidence for a minor**: supporting documents (`ajuploadsupporting_multiupload_1`) always, plus a **new
   evidence field `minorsconsentletter_multiupload_1`** when the minor is 16 or 17 on `received`, derived from the date
   (decision 2), never from any radio. The adult consent letter
   (`consentlettertolodgeonbehalfofanadult_multiupload_1`) is **never required for a minor**. So:
   - `EvidenceField` gains `MINOR_CONSENT_LETTER("minorsconsentletter_multiupload_1", "84a9c547-5ea7-5413-b032-fca38c2113ba")`,
     the existing V47 type **"Minors Consent Letter (16-17 years)"**, which the Power App files these letters under and
     whose documents were migrated under it. No new type is seeded (Steve confirmed 2026-12-14).
   - The upload route accepts the third field on any draft (as 5a accepts both fields on any draft; the route is not
     branch-aware). The OpenAPI enum follows `EvidenceField.values()`.
   - Every live file is queued at submit as today, including one held on a route that no longer needs it (5a's rule).
   - Held but unrequired evidence is not refused.
8. **`journeytype_radios_1`**: `Adult` → `type = Adult`, `Minor` → `type = Minor`; anything else "This answer is not
   one of the choices"; missing "This answer is required".
9. **Branch-only answers follow phase 1's rule** (plan 20261213, decision 3): an answer that writes a column, or is a
   structured answer, of the other route is refused by name with "This answer is not part of this application". Web
   sends only on-route answers (`onRouteAnswers`, `dropOffRouteAnswers`), so a real applicant never sees this; it
   stops an adult's stale name or address being filed on a minor's case, and the reverse.
   - Refused on the minor route: `ajyourself_radios_1`, `legalrepresentative_text_1`, `legalrepresentative_email_1`,
     `legalrepresentative_address_1`, `ajnewname_text_1..3`, `ajoldname_text_1..3`, `applicantsaddress_address_1`,
     `ajcurrentstatus_radios_1`, `dateofbirth_date_1`.
   - Refused on the adult route: every `parentsdetails_*`, `additionalparentdetails_*`, `minorsnewname_*`,
     `minorsoldname_*`, `minorsmaritalstatus_radios_1`, `minorsdateofbirthandstatus_date_1` and
     `onbehalfofminordeclaration_checkboxes_1`.
   - The three upload answers (`ajuploadsupporting_multiupload_1`,
     `consentlettertolodgeonbehalfofanadult_multiupload_1`, `minorsconsentletter_multiupload_1`) stay accepted on any
     route and store nothing, as phase 1's `theConsentLetterIsAcceptedOnAnyBranchAndStoresNothing` pins: their lists
     are never read.
   - With `journeytype_radios_1` missing or unknown, neither set is refused (the type refusal is enough).
10. **The minor's names**: `minorsnewname_text_1..3` → `newForename`, `newMiddleName`, `newSurname`, and
    `minorsoldname_text_1..3` → `oldForename`, `oldMiddleName`, `oldSurname`, by the same `text()` rules as the
    adult's (forename and surname required, middle optional, trimmed). The deed, the Gazette sheet and the dashboard
    read them there.
11. **Declarations.** On the minor route `onbehalfofminordeclaration_checkboxes_1` is required and must hold the
    captured sentence **"By ticking this box I/we hereby declare on behalf of the minor that I/we agree to the above
    statements."** (journey-map §5.1, verbatim, full stop included), as one string or inside a list, exactly as
    `ajconsent_checkboxes_1` is read (generalise `declaration()` to take the field and the sentence; do not copy it).
    Missing or wrong: "The declaration must be agreed to". **`ajconsent_checkboxes_1` is also required on the minor
    route** (journey-map §6: the minor passes through both). Neither is stored.
12. **The case is otherwise made as an adult's**: `postCounter = Online`, `inPerson = false`, `dateReceived = received`,
    `nationalitySection` from the citizenship record (Unknown when none), `maritalStatus = Single` (decision 1),
    `urgency` left to the entity default (`Normal`), as for adults. The mapped minor case must pass
    `DeedPollValidation.validate` for `Minor` with no errors; the mapper test asserts it.
13. **Refusals name journey fields, by route.** `JOURNEY_FIELD` stays the adult map. A minor map overrides it:
    `newForename`/`newMiddleName`/`newSurname` → `minorsnewname_text_1/2/3`, `oldForename`/`oldMiddleName`/
    `oldSurname` → `minorsoldname_text_1/2/3`, `applicantAddress1/2`, `applicantTownCity`, `applicantPostcode` →
    `parentsdetails_address_1`, `maritalStatus` → `minorsmaritalstatus_radios_1`, `ageOfMinor`, `ageOfMinorMonths`,
    `minorDateOfBirth` → `minorsdateofbirthandstatus_date_1`, `parents` → `parentsdetails_text_5`. `journeyField`
    takes the case type (`journeyField(String column, DeedPollType type)`), and `CitizenApplicationCheck` passes the
    patch's type, so a validation error on a minor case names a minor field.
14. **The dashboard titles a minor draft by the minor's new name.** `CitizenApplicationRepository.list` reads
    `minorsnewname_text_1..3` when `journeytype_radios_1 = Minor`, and `ajnewname_text_1..3` otherwise. A submitted
    application's title is already the case's new name, which is now the minor's.
15. **One migration, and only for the CHECK.** V66's `deedpoll_ownedstage_field_check` allows exactly two names, so a
    third field's stage would be refused at admission. Add `V{next}__minor_consent_letter_field.sql`, **taking the
    next free V-number when the migration is written** (V66 is the latest at this plan's base; never reserve a number,
    and never edit a V-file once its preview has deployed: previews migrate AAT's database). It drops
    `deedpoll_ownedstage_field_check` and adds it again with the three names. Nothing else: the type already exists
    (V47), the shape CHECK and the trigger are field-agnostic. Its rollback comment: the old code never writes the
    third name, so the wider CHECK can stay.
16. **No new write path, and no new audit action.** The case is created through `createDeedPoll` (`CASE_CREATED`, as
    today), the upload records `CITIZEN_DOCUMENT_UPLOADED` with the field's name as today, and queueing records
    `CITIZEN_EVIDENCE_QUEUED`. No answer value (a name, a date of birth, a relationship) ever reaches an error, a log
    line, an audit detail or a test name.
17. **Jackson 2 only** (`com.fasterxml.jackson`, as the mapper uses today). No dependency changes.

## Out of scope

Web's pages and copy. A `MinorTransgender` route. A column for the relationships, the second parent or the parent's
address (the parent block stays exempt). Publishing anything new to staff or the judiciary. Any referral reason
(staff still choose `MinorAged16Or17Consented` and the like). Court orders and Gazette non-publication as questions
(decision 4). Any chart, flux or infra change. A fee for minors different from the adult fee.

## Risks to know about (do not redesign; record what you find in the Done-as notes)

- **An age that changes between payment start and submit.** Payment start and submit each take today in London. A
  minor who turns 16 between the two now needs the consent letter at submit (recoverable: the paid draft is kept,
  `HOLDS_MONEY`, and the citizen can upload the letter and submit again). One who turns 18 in between is refused at
  submit after paying; that draft is held and needs a refund by staff. Document both in `docs/CITIZEN-SUBMIT.md`
  (Open point 4).
- **The deed prints the age on the day received.** LOC022's "The minor is single and aged …" reads `ageOfMinor`, fixed
  at receipt, as a caseworker-entered age is today. No change.
- **The confirmation email's `applicant_name` is the minor's new name**, sent to the parent. Whether the Notify
  template reads well for a minor (and for phase 1's representative) is a content question (Open point 5).
- **The minor Gazette sheet now carries the parent** as representative (decision 6). Check the adult Gazette sheet
  and the deed: neither may print the parent where a legal representative would be wrong for a minor; record what
  you find.
- **Deed, CCD and linking**: `DeedRouting` gives Minor the LOC022 deed, whose fields are all filled by this mapping;
  `ccd/` has no Minor branch; `CitizenApplications.draftKind`/`caseKind` already know `minor`. Nothing found to break,
  but `CitizenSubmitControllerTest` proves a minor case can be created and read back by staff.

## Constraints

- **Run Gradle in the foreground only, never in the background**, with a 600000 ms timeout, one command at a time,
  under `flock /tmp/sonar-full-suite.lock`. Before starting one, check `pgrep -f 'gradlew|GradleWorkerMain'` and wait
  if another build is running (another session may be using the machine). If a build outlives the cap, stop and
  record it; never start a second.
- **Never edit a committed Flyway migration**, never edit a V-file once its preview has deployed, and take the next
  free V-number only when the migration is written.
- No live CCD, CDAM, IDAM or payment calls in any test: WireMock and the existing stubs only.
- No citizen DTO may depend on a caseworker one (`NamespaceSeparationSecurityTest`).
- Never edit `src/test/resources/reference/`.
- A container or Testcontainers timeout is an environment failure: re-run once, then record it rather than changing
  tests.
- If a validation command is red on the untouched base, stop and record it; do not fix unrelated failures.

## Development Approach

- One task at a time, in order. Commit after each, with a message naming it.
- Tests first for every rule. Postgres-backed tests for the CHECK and the queue statement.
- Never put an answer value in an error, a log line or a test name. Test data is synthetic.

## Validation Commands

Run from this repository root, in the foreground, one at a time. They must be green after every task.

```bash
JAVA_TOOL_OPTIONS=-XX:UseSVE=0 TESTCONTAINERS_RYUK_DISABLED=true flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

`checkstyle.sh` must print `checkstyle: OK`. In a fresh worktree run `./gradlew writeCheckstyleConfig` once first.

## Implementation Steps

### Task 1: The minor's consent letter as a third evidence field
- [x] The migration (decision 15): `V{next}__minor_consent_letter_field.sql` replaces
  `deedpoll_ownedstage_field_check` with the three names, with a header comment naming this plan and a rollback note.
- [x] `EvidenceField`: `MINOR_CONSENT_LETTER` (decision 7); its javadoc says three pages and names the new migration's
  CHECK instead of "V66's CHECK holds the same two names".
- [x] `CitizenEvidenceRepository.queue`: build the `CASE field WHEN … THEN …` from `EvidenceField.values()` (bind
  parameters, never concatenated values), so a field can never be queued with a null type (V66's shape CHECK would
  then fail the whole submit).
- [x] `CitizenDocumentController`'s upload description names the three fields.
- [x] Tests: `DraftStagingTest` (Postgres): the CHECK admits every `EvidenceField.wireName()` and refuses another
  name; every `EvidenceField.documentTypeId()` is a row of `deedpoll_supportingdocumenttype` after migration.
  `CitizenDocumentControllerTest`: a file uploaded under `minorsconsentletter_multiupload_1` is 201 and listed with
  that field. A queue test (in `CitizenSubmitEvidenceTest` or beside the repository) shows a minor letter's stage
  queued with type `84a9c547-…`. `OpenAPICitizenSecurityTest`'s enum assertion already follows `EvidenceField`;
  reword its DisplayName ("the field names").
  Done as: V67 (the next free number); the queue test is `DraftStagingTest.submitsQueueFilesEachFieldUnderItsOwnType`,
  calling `CitizenEvidenceRepository.queue` against Postgres; the type check reads the migrations' text, because other
  tests in that database clear the document types; `SdkMigrationOrderTest` now expects V1 to V67.

### Task 2: Map the minor journey
- [x] `CitizenAnswerMapping`: an entry for each of the 21 minor fields (`parentsdetails_text_5`, `_text_6`, `_text_4`,
  `_text_2`, `parentsdetails_address_1`, `parentsdetails_radios_1`, `additionalparentdetails_text_1..4`,
  `minorsnewname_text_1..3`, `minorsoldname_text_1..3`, `minorsmaritalstatus_radios_1`,
  `minorsdateofbirthandstatus_date_1`, `minorsconsentletter_multiupload_1`, `onbehalfofminordeclaration_checkboxes_1`),
  each with its target and rule from decisions 1, 2, 6, 7, 10 and 11; reword `journeytype_radios_1` (decision 8),
  `ajyourself_radios_1` and the adult-only rows (refused on the minor route, decision 9), and `dateofbirth_date_1`
  (the adult's; refused on the minor route). Place the minor rows after the adult-only rows and before
  `ajnationality_radios_1`, with `onbehalfofminordeclaration_checkboxes_1` after the citizenship inputs.
- [x] `citizen-journey-fields.json`: the 21 names; extend `source` to say they come from web's minor journey plan
  (give its path as it stands at implementation time), not yet on web master. Keep `2022503831c4` in it. Do not
  regenerate from web.
- [x] `CitizenApplicationMapper`:
  - `journeyType` accepts `Minor` (decision 8) and `toPatch` branches on the route.
  - Adult route: as today, plus the minor-only refusals (decision 9).
  - Minor route: no `whoseName` (`ajyourself_radios_1` is refused), the minor's names (decision 10), the parent and
    the second parent, `parents` and the parent's address onto the applicant columns (decision 6), the marital gate
    (decision 1), the date of birth and age (decision 2, a small pure helper such as `minorAge(answers, received)`
    returning the parsed date and `Period`, or the refusal), both declarations (decision 11), and the adult-only
    refusals (decision 9). Email, telephone, nationality and section exactly as for adults.
  - `declaration()` takes the field and the sentence; `address()` is reused with `parentsdetails_address_1`.
  - The minor `JOURNEY_FIELD` overrides and `journeyField(column, type)` (decision 13); update the one caller in
    `CitizenApplicationCheck`, and the `DeedPollSchemas.parseCreate` refusal mapping inside `toPatch`, to pass the
    type.
- [x] `CitizenApplicationMapperTest` (names in prose, never values):
  - a complete minor draft maps to `type = Minor`, the minor's names, `parents`, the applicant address and contact
    columns, `maritalStatus = Single`, `minorDateOfBirth`, `ageOfMinor`, `ageOfMinorMonths`, `inPerson = false`,
    `postCounter = Online`, the parent as representative (name and address), the relationships and second parent stored, never `MinorTransgender`; and passes
    `DeedPollValidation.validate` for Minor with no errors (apply the patch to a `DeedPoll` as
    `CitizenApplicationCheck.patchOf` does);
  - `parents` with one person, with two, with and without middle names;
  - the age at its edges against the test's fixed `RECEIVED`: born on `RECEIVED` (accepted, 0 and 0), the day before
    the 18th birthday (accepted, 17 and 11), the 18th birthday (refused), a day after `RECEIVED` (refused), born on 29
    February with `RECEIVED` on 28 February and on 1 March of the 18th year; and the months count;
  - an unreal date (31 February), a part that is not digits, a missing part, a year under 1000, and a list or string
    instead of the composite, each refused on `minorsdateofbirthandstatus_date_1`;
  - `minorsmaritalstatus_radios_1` Yes refused with the adult wording, missing and unknown refused;
  - `parentsdetails_radios_1` Yes without the additional parent refused by each field; No with an additional-parent
    answer refused;
  - each required minor answer missing, and each bounded part over 100 characters, refused by its field name;
  - the minor declaration missing or wrong refused, accepted as a string and inside a list; `ajconsent_checkboxes_1`
    still required on the minor route;
  - each adult-only answer on a minor draft refused by name, and each minor-only answer on an adult draft refused by
    name; the three upload answers accepted on either route, storing nothing;
  - `minorsdateofbirthandstatus_number_1` and `minorsdateofbirthandstatus_radios_1` refused as unknown answers;
  - a minor's column refusal is reported under its minor journey field (decision 13);
  - `noValueReachesARefusal` extended with minor values (a distinctive name, relationship and date that must not
    appear in any refusal).
  Done as: the plan says 21 minor fields but its own list names 20, and the 20 are what web's plan names, so 20 are
  pinned (44 journey fields in all). The doc's 20 rows and reworded route rows are written here, because the pinned
  test reads the doc; Task 5 still adds the branch-only paragraph, the source line and "For decision".
  `parentRelationship`, `secondParentName` and `secondParentRelationship` have writers in `DeedPollFields` and no
  reader and no `DeedPollSchemas` rule, so no write body (staff or OpenAPI) can name them and no read model changes;
  the mapper sets them on the patch after `parseCreate`. `DeedPollColumnsTest` holds them as their own exemption
  (writable, unreadable, absent from every write body). Because they are unreadable, `CASE_CREATED`'s audit value
  rows do not carry them (the audit diffs `readAll`); that closes when admin shows them. The parent's full name fills
  `representativeName` and the four representative address columns phase 1 writes (no `representativeBuildingNoName`,
  `representativeEmail` or `representativeCompany`). With no known route only the shared answers are checked.
  `CitizenApplicationMapper.minorAge(answers, received)` is public, for Task 3's test base. Web's plan is at the
  workspace's `.context/deed-poll-plans/web-20261214-citizen-minor-journey.md` (not in web's `docs/plans/` yet); its
  field names and declaration sentence agree with these.

### Task 3: Required evidence and the shared check
- [x] `CitizenApplicationCheck`: `requiredEvidence(JsonNode answers, DeedPollPatch patch)`: supporting documents
  always; the adult consent letter on the adult on-behalf branch only; `MINOR_CONSENT_LETTER` when the patch's type
  is Minor and its `ageOfMinor` is 16 or 17 (read through `DeedPollFields.asType`). Deriving it from the patch ties it
  to the same `received` the mapping used, so a check across midnight cannot disagree with itself.
  `requireEvidence` (under submit's lock) takes the patch `submit` already holds (the revision check guarantees the
  answers are the ones it was made from). Update the class javadoc: the minor route reaches `/ajuploadsupporting`
  through `/onbehalfofminordeclaration` and the minor supporting-documents page, and reaches no consent letter page
  unless 16 or 17 (record the web commit you read).
- [x] `CitizenSubmitTestBase`: `completeMinorAnswers(LocalDate dateOfBirth)` (synthetic parent, minor, address,
  nationality, both declarations, email, telephone), and `createDraft` also holds `MINOR_CONSENT_LETTER` when the
  answers are a minor's aged 16 or 17 today in London (use the mapper's helper, not a second age rule).
- [x] `CitizenSubmitControllerTest`: a minor draft with a stand-in payment is 201; the case, read as staff
  (`caseDetailAsStaff`), is `Minor` with the minor's names, `parents`, `ageOfMinor` and the parent's address; the
  confirmation row is queued to the submitter's email. A married minor's draft and an 18-year-old's are 400 naming
  their field, and no case, submission or payment use exists.
- [x] `CitizenSubmitEvidenceTest`: a minor aged 16 (and 17) without the minor letter is 400 on
  `minorsconsentletter_multiupload_1`; with it, both files are queued, the letter under `84a9c547-…`; a minor aged 15
  needs only supporting documents; a minor is never asked for the adult consent letter; a minor letter held by a
  15-year-old's draft is still queued (5a's rule).
- [x] `CitizenPaymentServiceTest` and `CitizenPaymentControllerTest`: payment start refuses a married minor, an
  18-year-old and a 16-year-old without the letter with the same 400 submit gives, with no payment row and no GOV.UK
  Pay call; a complete minor draft starts as an adult's does.
  Done as: `requiredEvidence(answers, patch)` reads `type` and `ageOfMinor` from the patch; a Minor case never asks
  for the adult consent letter, even with a stray `ajyourself_radios_1` (which the mapper refuses on that route
  anyway). `requireEvidence` takes the patch `submit` already holds. The javadoc records web origin/master `9e49028`
  (2026-12-14), which has not yet built the minor pages; the route is as journey-map §5 and web's minor plan state it.
  The staff case detail answers `minorDateOfBirth` as a timestamp (`yyyy-MM-ddT00:00:00`, its column's type), so the
  controller test compares the date prefix. The confirmation is asserted as one queued row for the case, whose
  `applicantEmail` is the parent's (the row holds no address).

### Task 4: The dashboard names a minor's draft
- [x] `CitizenApplicationRepository.list`: the title columns read `minorsnewname_text_1..3` when
  `journeytype_radios_1` is `Minor`, else `ajnewname_text_1..3` (decision 14), still only when each is a JSON string.
- [x] `CitizenDashboardListTest`: a minor draft's title is the minor's new name; an adult draft's is unchanged; a
  minor draft holding a stray `ajnewname_*` answer is titled from the minor's.
  Done as: one `CROSS JOIN LATERAL` picks the name fields' prefix (`minorsnewname_text_` only when
  `journeytype_radios_1` is the JSON string `Minor`), so the three title columns stay one statement and keep their
  JSON-string guard. `draftTitleAndKind`'s partial minor draft now names the minor under `minorsnewname_*`, and
  `minorDraftTitle` covers a minor draft, a minor draft with a stray adult name and an adult draft with a stray
  minor name.

### Task 5: The published contract and the docs
- [x] OpenAPI: the upload's `field` enum (from `EvidenceField`) and its description list three names; nothing else in
  the contract changes. Say in the Done-as note that web's copied spec
  (`libs/deed-poll-api-client/openapi.yaml`) needs a refresh for the enum, and admin's does not.
- [x] `docs/CITIZEN-ANSWER-MAPPING.md`: the 21 rows; the reworded `journeytype_radios_1`, `ajyourself_radios_1`,
  adult-only and `dateofbirth_date_1` rows; a short "Branch-only answers" paragraph (decision 9); the source line
  naming web's minor plan; under "For decision": showing the stored relationships and second parent to staff (an
  admin change), and that the parent's own address columns (`parentAddress1/2` and so on) stay unused.
- [x] `docs/CITIZEN-SUBMIT.md` "Which applications are accepted": the minor route (decisions 1, 2, 5, 6, 11); step 4's
  evidence sentence gains the minor letter at 16 or 17; the two age-change risks above.
- [x] `docs/CITIZEN-DOCUMENTS.md`: `field` takes three values, the third filed as "Minors Consent Letter (16-17 years)"
  (V47, `84a9c547-…`), and the requirement table gains it.
- [x] `docs/CITIZEN-DASHBOARD.md`: the `title` row (decision 14).
- [x] `CLAUDE.md`: in "Citizen submit turns a paid draft into a case", replace "Minors stay refused." with a bullet for
  the minor route (plan 20261214-citizen-minor-journey: `Minor` only, parent as contact on the applicant columns,
  `parents` names only, age from the date at the day received, married/18+/future refused, the minor letter at 16 or
  17); in the `/citizen/**` section, "`field` is one of exactly two names" becomes three.
- [x] In the Done-as note, say that web's minor plan waits for this deploy, and list anything found that web's plan
  must match (field names, the declaration sentence, `/dateofbirth` not shown to a minor).
  Done as: the upload's `field` enum already followed `EvidenceField.values()` and its description named the three
  fields (Task 1); only `OpenAPIWriteBodies`' javadoc changed here, so nothing else in the contract moved. Web's copied
  spec (`libs/deed-poll-api-client/openapi.yaml`) needs a refresh for the enum; admin's does not. The mapping page has
  20 minor rows, not 21 (Task 2's note), and the journey list's `source` now says 20 too. CITIZEN-DOCUMENTS has no
  requirement table, so its submit paragraph states the minor letter's rule. **Web's minor plan waits for this deploy**:
  the api refuses an unknown answer key, so web must not route the minor branch until it is live. What web's plan must
  match (checked against `.context/deed-poll-plans/web-20261214-citizen-minor-journey.md`, which agrees): the 20 field
  names; the declaration sentence exactly, full stop included; `/dateofbirth` not shown on the minor route (else every
  minor submit is refused on `dateofbirth_date_1`); `minorsdateofbirthandstatus_number_1` and `_radios_1` not built;
  `parentsdetails_radios_1` and `minorsmaritalstatus_radios_1` posting exactly `Yes`/`No`; the date as
  `{day, month, year}` text parts; and dropping off-route answers and files before payment start.

## Open points (Steve to confirm; implement the default stated unless he says otherwise)

Settled by Steve on 2026-12-14 and written into the decisions above: the parent is also the representative
(decision 6), the relationships are stored (decision 6), and the consent letter uses V47's type (decision 7).

4. **Which day fixes the age.** Default: the day received (submit), as decided. A minor who turns 18 between payment
   start and submit is refused after paying. Measuring at payment start instead would need the start day stored.
5. **The confirmation email for a minor** (and a representative): `applicant_name` is the new name of the person whose
   name changes, sent to the submitter. Check the Notify template's wording reads correctly; no code change expected.
6. **Coordination with web's plan** (settled 2026-12-14: checked against web's plan, which agrees on each point; see
   Task 5's Done-as). The points were: the 20 field names; the declaration sentence's exact
   text; that the minor route does not show `/dateofbirth` (else every minor submit is refused on
   `dateofbirth_date_1`); that `minorsdateofbirthandstatus_number_1` and `_radios_1` are not built; that
   `parentsdetails_radios_1` and `minorsmaritalstatus_radios_1` post exactly `Yes`/`No`; and that the date composite is
   `{day, month, year}`.

## Success criteria

- A parent's paid draft for an unmarried minor under 18 becomes one `Minor` case with the minor's names, `parents`,
  the date of birth and age, and the parent's address and contact, and the confirmation is queued to the submitter.
- A married minor, a subject aged 18 or over on the day received, and a future date of birth are refused at payment
  start and at submit, naming the field, before anything is created.
- A minor aged 16 or 17 cannot pay or submit without the minor's consent letter, which is filed under its type; no
  minor is asked for the adult consent letter.
- Every adult branch behaves exactly as before.
- Every validation command green.
