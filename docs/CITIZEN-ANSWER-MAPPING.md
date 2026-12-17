# Citizen answers to case columns

For Steve's review in the PR (plan `docs/plans/20261207-citizen-submit-and-confirmation.md`, decision 8). The code is
`domain/citizen/CitizenAnswerMapping` (this table) and `CitizenApplicationMapper` (the conversion). A test holds this
page to the table, and the table to `src/test/resources/citizen-journey/citizen-journey-fields.json`, taken from
deed-poll-web `origin/master` at `2022503831c4a4a931a59db9931eadcde199dd30` (2026-12-07), plus
`legalrepresentative_text_1`, `legalrepresentative_email_1`, `legalrepresentative_address_1` and
`consentlettertolodgeonbehalfofanadult_multiupload_1` from deed-poll-web's plan
`docs/plans/20261213-representative-branches.md`, not yet on web master, plus the 20 minor-route fields
(`parentsdetails_*`, `additionalparentdetails_*`, `minorsnewname_*`, `minorsoldname_*`, `minorsmaritalstatus_radios_1`,
`minorsdateofbirthandstatus_date_1`, `minorsconsentletter_multiupload_1`, `onbehalfofminordeclaration_checkboxes_1`)
from deed-poll-web's minor journey plan (plan `docs/plans/20261214-citizen-minor-journey.md` here; web's twin is
`.context/deed-poll-plans/web-20261214-citizen-minor-journey.md` in the workspace), not yet on web master, plus
`courtconsideration_checkboxes_1`, `courtconsideration_textarea_1` and `courtconsiderationdocuments_multiupload_1` from
plan `docs/plans/20261217-citizen-court-consideration.md` (decision 1; web's twin plan is not yet on web master).
Regenerate from web master once all merge.
A field added to the journey fails the api build until it is mapped or declared unstored here.

A draft that does not map is refused `400`, naming journey fields (and `citizenship.section`) only, never a value. An
answer key outside this table is refused too (`answers.<name>`), so the api must be deployed before a web change adds
a page. The draft's `progress` is navigation state and is not read.

**Branch-only answers.** `journeytype_radios_1` chooses the route. An answer that writes a column of the other route, or
is one of its structured answers, is refused by name: "This answer is not part of this application". Web sends only
on-route answers and drops an abandoned branch's before payment start, so a real applicant never sees this; it stops an
adult's stale name or address being filed on a minor's case, and the reverse. The three upload answers are accepted on
either route and store nothing. With `journeytype_radios_1` missing or unknown, only that refusal is given. On the minor
route a refusal of a case column names the minor's journey field (`minorsnewname_text_1` rather than
`ajnewname_text_1`, `parentsdetails_address_1` rather than `applicantsaddress_address_1`). The minor's age-in-years
number and "aged 16 or 17?" radio are not built and are refused as unknown answers: the age comes from the date of
birth alone.

| Journey field | Case column | Rule |
|---|---|---|
| `journeytype_radios_1` | `type` | Required: `Adult` becomes Adult and `Minor` becomes Minor (never MinorTransgender); anything else is refused. It chooses the route, and each route refuses the other's answers by name. |
| `ajyourself_radios_1` | not stored | Required: "Yes, I am changing my own name", "No, I am a legal representative changing a client's name" or "No, I am completing this form on behalf of someone else, who is unable to complete the form", by exact text; anything else is refused. The two latter branches require the three "Your details" answers below, and changing one's own name refuses them. No column records the branch. Adult route only; refused on the minor route. |
| `consentlettertolodgeonbehalfofanadult_multiupload_1` | not stored | The on-behalf branch's consent letter. The answer's list is never read: the files are the draft's own uploads under this field (`POST /citizen/applications/{id}/documents`). The on-behalf branch requires at least one (400 on this field at payment start and submit), and submit queues them for the case as "Consent letter to lodge on behalf of an adult". |
| `legalrepresentative_text_1` | `representativeName` | Required on the legal-representative and on-behalf branches, trimmed, at most 100 characters; refused on changing one's own name. Adult route only; refused on the minor route. |
| `legalrepresentative_email_1` | `representativeEmail` | Required on the legal-representative and on-behalf branches, trimmed, at most 256 characters, one address (the same rule as `submittersemailaddress_email_1`); refused on changing one's own name. Adult route only; refused on the minor route. |
| `legalrepresentative_address_1` | `representativeAddress1`, `representativeAddress2`, `representativeTownCity`, `representativePostcode` | Required on the legal-representative and on-behalf branches, by exactly the `applicantsaddress_address_1` rule onto the representative columns; refused on changing one's own name. Adult route only; refused on the minor route. |
| `ajnewname_text_1` | `newForename` | Required, trimmed. Adult route only; refused on the minor route. |
| `ajnewname_text_2` | `newMiddleName` | Optional, trimmed; blank is not stored. Adult route only; refused on the minor route. |
| `ajnewname_text_3` | `newSurname` | Required, trimmed. Adult route only; refused on the minor route. |
| `ajoldname_text_1` | `oldForename` | Required, trimmed. Adult route only; refused on the minor route. |
| `ajoldname_text_2` | `oldMiddleName` | Optional, trimmed; blank is not stored. Adult route only; refused on the minor route. |
| `ajoldname_text_3` | `oldSurname` | Required, trimmed. Adult route only; refused on the minor route. |
| `applicantsaddress_address_1` | `applicantAddress1`, `applicantAddress2`, `applicantTownCity`, `applicantPostcode` | Line one, city, postcode and country are required (parts at most 100 characters, postcode 10). Line two, county and a country outside England, Scotland, Wales, Northern Ireland and the UK are joined with ", " into `applicantAddress2`. Adult route only; refused on the minor route. |
| `ajcurrentstatus_radios_1` | `maritalStatus` | The four captured sentences become Single, MarriedCivilPartnership, Widowed, DivorcedDissolved. Adult route only; refused on the minor route. |
| `parentsdetails_text_5` | `parents`, `representativeName` | The forenames of the person with parental responsibility: required, trimmed, at most 100 characters; part of the person's full name (blanks skipped, single spaces). That full name is the representative's name and the first name in `parents`. Minor route only; refused on the adult route. |
| `parentsdetails_text_6` | `parents`, `representativeName` | Their middle names: optional, trimmed, at most 100 characters; part of the person's full name (blanks skipped, single spaces). Minor route only; refused on the adult route. |
| `parentsdetails_text_4` | `parents`, `representativeName` | Their surname: required, trimmed, at most 100 characters; part of the person's full name (blanks skipped, single spaces). Minor route only; refused on the adult route. |
| `parentsdetails_text_2` | `parentRelationship` | Their relationship to the minor: required, trimmed, at most 100 characters. Not printed on the deed, and not yet shown to staff. Minor route only; refused on the adult route. |
| `parentsdetails_address_1` | `applicantAddress1`, `applicantAddress2`, `applicantTownCity`, `applicantPostcode`, `representativeAddress1`, `representativeAddress2`, `representativeTownCity`, `representativePostcode` | Required, by exactly the `applicantsaddress_address_1` rule, onto both the applicant columns (correspondence and the deed's post) and the representative columns (the minor Gazette sheet publishes the representative, never the applicant). Minor route only; refused on the adult route. |
| `parentsdetails_radios_1` | not stored | Required: `Yes` or `No`, whether a second person has parental responsibility. `Yes` requires the additional parent's answers; `No` refuses them. Minor route only; refused on the adult route. |
| `additionalparentdetails_text_1` | `parents`, `secondParentName` | The second person's forenames: required on `Yes`, trimmed, at most 100 characters; part of the person's full name (blanks skipped, single spaces). That full name is `secondParentName` and follows " and " in `parents`. Minor route only; refused on the adult route. |
| `additionalparentdetails_text_2` | `parents`, `secondParentName` | Their middle names: optional, trimmed, at most 100 characters; part of the person's full name (blanks skipped, single spaces). Minor route only; refused on the adult route. |
| `additionalparentdetails_text_3` | `parents`, `secondParentName` | Their surname: required on `Yes`, trimmed, at most 100 characters; part of the person's full name (blanks skipped, single spaces). Minor route only; refused on the adult route. |
| `additionalparentdetails_text_4` | `secondParentRelationship` | Their relationship to the minor: required on `Yes`, trimmed, at most 100 characters. Not yet shown to staff. Minor route only; refused on the adult route. |
| `minorsnewname_text_1` | `newForename` | Required, trimmed. Minor route only; refused on the adult route. |
| `minorsnewname_text_2` | `newMiddleName` | Optional, trimmed; blank is not stored. Minor route only; refused on the adult route. |
| `minorsnewname_text_3` | `newSurname` | Required, trimmed. Minor route only; refused on the adult route. |
| `minorsoldname_text_1` | `oldForename` | Required, trimmed. Minor route only; refused on the adult route. |
| `minorsoldname_text_2` | `oldMiddleName` | Optional, trimmed; blank is not stored. Minor route only; refused on the adult route. |
| `minorsoldname_text_3` | `oldSurname` | Required, trimmed. Minor route only; refused on the adult route. |
| `minorsmaritalstatus_radios_1` | `maritalStatus` | Required: `No` becomes Single; `Yes` is refused ("A minor who is or has been married or in a civil partnership must apply as an adult"). Minor route only; refused on the adult route. |
| `minorsdateofbirthandstatus_date_1` | `minorDateOfBirth`, `ageOfMinor`, `ageOfMinorMonths` | Required: `day`, `month` and `year`, each text of 1 to 4 digits, year at least 1000, a real calendar date (web's `parseDateParts`). The age on the day received is `ageOfMinor` (years) and `ageOfMinorMonths` (months past the last birthday). A date after that day, or an age of 18 or more on it, is refused. Also the date the citizenship derivation reads. Minor route only; refused on the adult route. |
| `minorsconsentletter_multiupload_1` | not stored | The minor's consent letter. The answer's list is never read: the files are the draft's own uploads under this field. A minor aged 16 or 17 on the day received requires at least one (400 on this field at payment start and submit), and submit queues them for the case as "Minors Consent Letter (16-17 years)". Accepted on any route. |
| `ajnationality_radios_1` | `nationality` | British citizen, British dependent territories citizen and Commonwealth citizen become their members; "None of these" becomes Unknown. |
| `ajuploadsupporting_multiupload_1` | not stored | The answer's list is never read: the files are the draft's own uploads under this field. Every branch requires at least one (400 on this field at payment start and submit), and submit queues them for the case as "Other Supporting Document". |
| `courtconsideration_checkboxes_1` | `citizenConsiderations` | "Is there anything you want the court to consider?", on either route. The values are codes, never labels: `NonPublication`, `DomesticAbuse`, `SeparatedOrEstranged`, `DeclarantRequirementsNotMet` and `Other` (each a `ReferralReason` member's name) and `None` ("No, there is nothing else"). Present, it must be a non-empty list (or the one string a single ticked box posts), every value a code ("This answer is not one of the choices"), none twice, and `None` only on its own. `None` stores the empty list `{}`; reasons are stored in that order, without `None`. **Absent stores null** (never asked), so a draft from before web asks still submits; requiring it is a later change once web has shipped and no older draft is in flight. Staff cannot write the column. |
| `courtconsideration_textarea_1` | `citizenConsiderationDetails` | "Tell us more". Required beside any reason: trimmed, 1 to 1,000 characters with a CRLF or a lone CR counted once (the referral notes cap, so the words fit a referral whole). Beside `None`, or with no checkboxes answer, it is refused "This answer is not part of this application" unless blank, and null is stored. Staff cannot write the column. |
| `courtconsiderationdocuments_multiupload_1` | not stored | The answer's list is never read: the files are the draft's own uploads under this field. Never required, and submit queues them for the case as "Evidence for a request to the court", including beside `None`. Accepted on any route. |
| `ajconsent_checkboxes_1` | not stored | Required: must hold the journey's declaration sentence, as the one string a single ticked box posts or inside a list (web stores the string). The submission is the declaration. |
| `submittersemailaddress_email_1` | `applicantEmail` | Required, trimmed, at most 256 characters, one address. Also where the confirmation email goes. |
| `contacttelephonenumber_number_1` | `applicantTelephone` | Required, trimmed, at most 50 characters. |
| `placeofbirth_select_1` | not stored | An input to the citizenship section, which is stored. The case has no column for an adult's place of birth. |
| `dateofbirth_date_1` | not stored | An input to the citizenship section, which is stored. The case has no column for an adult's date of birth. Adult route only; refused on the minor route. The minor's citizenship is derived from `minorsdateofbirthandstatus_date_1`. |
| `naturalisation_radios_1` | not stored | An input to the citizenship section, which is stored. |
| `parentstatusatbirth_radios_1` | not stored | An input to the citizenship section, which is stored. |
| `britishcitizen_radios_1` | not stored | An input to the citizenship section, which is stored. |
| `onbehalfofminordeclaration_checkboxes_1` | not stored | Required on the minor route: must hold "By ticking this box I/we hereby declare on behalf of the minor that I/we agree to the above statements.", as one string or inside a list. `ajconsent_checkboxes_1` is required too. No column is written. Minor route only; refused on the adult route. |

## From the draft's citizenship record

`citizenship.section` becomes `nationalitySection`: "Section 1 (1)" is Section1, "Section 11 (1)" Section11, "Section 37
(1)" Section37, "Section 6 (1)" Section6. No section (awaiting a caseworker) is Unknown. Any other text is refused on
`citizenship.section`. `citizenship.provenance` is not stored.

## Set by the server, never by the draft

`postCounter` is Online, `inPerson` is false (the submission validation requires the column, the journey never asks, and an
online application is not made in person) and `dateReceived` is the day of submission, so the case gets its reference year.
`feeReference` comes from the payment, not from an answer: it is the verified GOV.UK Pay payment ID, set in
`CitizenSubmitService.persist` after the gate answers, and read-only to staff on the case (`docs/CITIZEN-SUBMIT.md`). Everything
else a caseworker-created case gets (privacy, state, defaults) comes from `DeedPollService.createDeedPoll`.

## For decision

- The court-consideration answers raise nothing on their own (Steve, 2026-12-17, "flag only"): no referral, and
  `referToMasterChoice`, `referralNotes`, the Gazette fields and `urgency` are not set from them. They are on the staff
  case detail (and its `readOnlyFields`) and in `CASE_CREATED`'s value rows, and on no judicial view.

- An adult's date and place of birth are dropped; only the derived section survives. Say if a case note should carry them.
- The country of an address in England, Scotland, Wales, Northern Ireland or the UK is dropped (no column); an overseas
  country is kept in `applicantAddress2`.
- A minor's `parentRelationship`, `secondParentName` and `secondParentRelationship` are stored but not readable: no staff
  read model, admin view or audit value row carries them yet. Showing them to staff is an admin change (and makes them
  readable here). Until then they are not in `CASE_CREATED`'s value rows.
- The parent-block address columns (`parentAddress1`, `parentAddress2`, `parentTownCity`, `parentPostcode`,
  `parentCountry`) stay unused: the parent's address is on the applicant and representative columns.
- On the minor route `representativeName` and the representative address are the parent's, because the minor Gazette
  sheet publishes the representative. `representativeEmail` and `representativeCompany` are left empty.
