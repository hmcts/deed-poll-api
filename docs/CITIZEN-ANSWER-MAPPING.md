# Citizen answers to case columns

For Steve's review in the PR (plan `docs/plans/20261207-citizen-submit-and-confirmation.md`, decision 8). The code is
`domain/citizen/CitizenAnswerMapping` (this table) and `CitizenApplicationMapper` (the conversion). A test holds this
page to the table, and the table to `src/test/resources/citizen-journey/citizen-journey-fields.json`, taken from
deed-poll-web `origin/master` at `2022503831c4a4a931a59db9931eadcde199dd30` (2026-12-07), plus
`legalrepresentative_text_1`, `legalrepresentative_email_1`, `legalrepresentative_address_1` and
`consentlettertolodgeonbehalfofanadult_multiupload_1` from deed-poll-web's plan
`docs/plans/20261213-representative-branches.md`, not yet on web master (regenerate from web master once it merges).
A field added to the journey fails the api build until it is mapped or declared unstored here.

A draft that does not map is refused `400`, naming journey fields (and `citizenship.section`) only, never a value. An
answer key outside this table is refused too (`answers.<name>`), so the api must be deployed before a web change adds
a page. The draft's `progress` is navigation state and is not read.

| Journey field | Case column | Rule |
|---|---|---|
| `journeytype_radios_1` | `type` | `Adult` becomes Adult. `Minor` is refused: the minor journey is not built. |
| `ajyourself_radios_1` | not stored | Required: "Yes, I am changing my own name", "No, I am a legal representative changing a client's name" or "No, I am completing this form on behalf of someone else, who is unable to complete the form", by exact text; anything else is refused. The two latter branches require the three "Your details" answers below, and changing one's own name refuses them. No column records the branch. |
| `consentlettertolodgeonbehalfofanadult_multiupload_1` | not stored | The on-behalf branch's consent letter. The answer's list is never read: the files are the draft's own uploads under this field (`POST /citizen/applications/{id}/documents`). The on-behalf branch requires at least one (400 on this field at payment start and submit), and submit queues them for the case as "Consent letter to lodge on behalf of an adult". |
| `legalrepresentative_text_1` | `representativeName` | Required on the legal-representative and on-behalf branches, trimmed, at most 100 characters; refused on changing one's own name. |
| `legalrepresentative_email_1` | `representativeEmail` | Required on the legal-representative and on-behalf branches, trimmed, at most 256 characters, one address (the same rule as `submittersemailaddress_email_1`); refused on changing one's own name. |
| `legalrepresentative_address_1` | `representativeAddress1`, `representativeAddress2`, `representativeTownCity`, `representativePostcode` | Required on the legal-representative and on-behalf branches, by exactly the `applicantsaddress_address_1` rule onto the representative columns; refused on changing one's own name. |
| `ajnewname_text_1` | `newForename` | Required, trimmed. |
| `ajnewname_text_2` | `newMiddleName` | Optional, trimmed; blank is not stored. |
| `ajnewname_text_3` | `newSurname` | Required, trimmed. |
| `ajoldname_text_1` | `oldForename` | Required, trimmed. |
| `ajoldname_text_2` | `oldMiddleName` | Optional, trimmed; blank is not stored. |
| `ajoldname_text_3` | `oldSurname` | Required, trimmed. |
| `applicantsaddress_address_1` | `applicantAddress1`, `applicantAddress2`, `applicantTownCity`, `applicantPostcode` | Line one, city, postcode and country are required (parts at most 100 characters, postcode 10). Line two, county and a country outside England, Scotland, Wales, Northern Ireland and the UK are joined with ", " into `applicantAddress2`. |
| `ajcurrentstatus_radios_1` | `maritalStatus` | The four captured sentences become Single, MarriedCivilPartnership, Widowed, DivorcedDissolved. |
| `ajnationality_radios_1` | `nationality` | British citizen, British dependent territories citizen and Commonwealth citizen become their members; "None of these" becomes Unknown. |
| `ajuploadsupporting_multiupload_1` | not stored | The answer's list is never read: the files are the draft's own uploads under this field. Every branch requires at least one (400 on this field at payment start and submit), and submit queues them for the case as "Other Supporting Document". |
| `ajconsent_checkboxes_1` | not stored | Required: must hold the journey's declaration sentence, as the one string a single ticked box posts or inside a list (web stores the string). The submission is the declaration. |
| `submittersemailaddress_email_1` | `applicantEmail` | Required, trimmed, at most 256 characters, one address. Also where the confirmation email goes. |
| `contacttelephonenumber_number_1` | `applicantTelephone` | Required, trimmed, at most 50 characters. |
| `placeofbirth_select_1` | not stored | An input to the citizenship section, which is stored. The case has no column for an adult's place of birth. |
| `dateofbirth_date_1` | not stored | An input to the citizenship section, which is stored. The case has no column for an adult's date of birth. |
| `naturalisation_radios_1` | not stored | An input to the citizenship section, which is stored. |
| `parentstatusatbirth_radios_1` | not stored | An input to the citizenship section, which is stored. |
| `britishcitizen_radios_1` | not stored | An input to the citizenship section, which is stored. |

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

- An adult's date and place of birth are dropped; only the derived section survives. Say if a case note should carry them.
- The country of an address in England, Scotland, Wales, Northern Ireland or the UK is dropped (no column); an overseas
  country is kept in `applicantAddress2`.
