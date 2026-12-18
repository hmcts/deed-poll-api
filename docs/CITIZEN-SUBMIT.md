# Citizen submit and confirmation

Plan `docs/plans/completed/20261207-citizen-submit-and-confirmation.md` (Steve, 2026-12-07). The journey is: complete the
application, pay, submit, and the application is confirmed and in the admin queue. A case is never created unpaid, so
`docs/plans/unpaid-online-applications.md`'s lifecycle does not apply to this route.

## Which applications are accepted

Adult applications and a parent's application for a minor. Of an adult's three
`/ajyourself` answers, all three are accepted (plan `docs/plans/20261213-citizen-representative-branches.md`, Steve,
2026-12-13): the applicant changing their own name, a legal representative changing a client's name, and somebody
completing the form on behalf of an adult who cannot. On the two latter branches the "Your details" answers
(`legalrepresentative_*`) are required and become the case's `representativeName`, `representativeEmail` and
representative address columns; on the own-name branch they are refused. Everything else is the same on every branch:
the applicant columns hold the person whose name changes, `submittersemailaddress_email_1` is still the case's
`applicantEmail` and receives the confirmation (the submitter, who on the two latter branches is the representative or
helper), and the fee is the same. No column records which branch an application came from. Supporting documents, and on
the on-behalf branch the consent letter, are required uploads (plan 20261214-citizen-5a): submit queues them for the new
case (`docs/CITIZEN-DOCUMENTS.md`). The rules are in `docs/CITIZEN-ANSWER-MAPPING.md`.

**The minor route** (plan `docs/plans/20261214-citizen-minor-journey.md`, Steve, 2026-12-14), chosen by
`journeytype_radios_1 = Minor`:

- Every citizen minor is `Minor`, never `MinorTransgender` (staff change the type if needed), and pays the same fee.
- The person with parental responsibility submits and is the contact: their address fills the applicant columns (where
  correspondence and the deed are posted) and the representative columns (the minor Gazette sheet publishes the
  representative, never the applicant), their full name is `representativeName`, and
  `submittersemailaddress_email_1` and the telephone number are theirs. `parents` is the persons' names only ("Jane
  Mary Smith and John Smith"), because LOC022 prints it; the relationships and the second person's name are stored in
  `parentRelationship`, `secondParentRelationship` and `secondParentName`, not yet shown to staff.
- The minor's new and old names fill the name columns. The minor's marital status must be `No` (Single): a married
  minor is refused, and must apply as an adult.
- The age comes from `minorsdateofbirthandstatus_date_1` alone, measured on the day received (today in
  `Europe/London`, the case's `dateReceived`): `ageOfMinor` in years, `ageOfMinorMonths` the months since the last
  birthday, and `minorDateOfBirth`. A date after that day, or an age of 18 or more on it, is refused (someone born on
  29 February is 18 on 1 March in a common year). A minor aged 16 or 17 on that day needs the minor's consent letter.
- Both declarations are required: `onbehalfofminordeclaration_checkboxes_1` ("By ticking this box I/we hereby declare
  on behalf of the minor that I/we agree to the above statements.") and `ajconsent_checkboxes_1`.
- An adult-route answer on a minor's draft, or a minor-route answer on an adult's, is refused by name; the minor route
  refuses `dateofbirth_date_1`, because the minor's citizenship is derived from the minor's own date of birth.

**The age can change between payment start and submit.** Both take today in London. A minor who turns 16 in between
needs the consent letter at submit: recoverable, because the paid draft is kept (`HOLDS_MONEY`) and the citizen can
upload the letter and submit again. One who turns 18 in between is refused at submit after paying; that draft is held
and needs a refund by staff. Measuring at payment start instead would need the start day stored (open point 4 of the
plan).

## The order of `POST /citizen/applications/{id}/submit`

1. Load the draft, owner-scoped, `FOR UPDATE`. Another citizen's, an expired and an unknown draft are one 404.
2. Already submitted: answer 200 with the existing reference, without verifying payment again or creating anything.
3. Creation switch (`CASE_CREATION_ENABLED`; off in prod): 503, before a reference is allocated or a payment is asked
   about. `DeedPollService`'s own refusal is mapped to the same 503.
4. Map the answers (`docs/CITIZEN-ANSWER-MAPPING.md`), check the correspondence email and the existing submission
   completeness rules: 400 naming fields only, before any payment is verified and before anything is written. This is
   `CitizenApplicationCheck`, the same check payment start runs before creating a payment, so a draft that reaches here
   paid normally maps; it can still refuse if the draft changed after payment. It also requires the evidence the route
   needs (plan 20261214-citizen-5a, decision 6): a live uploaded file under `ajuploadsupporting_multiupload_1` on every
   branch, under `consentlettertolodgeonbehalfofanadult_multiupload_1` on the adult on-behalf branch, and under
   `minorsconsentletter_multiupload_1` for a minor aged 16 or 17 on the day received (never the adult letter for a
   minor), each missing one a 400 on that field. Submit asks again under the draft lock, because a file removal locks the draft too.
5. `PaymentGate.verify(uid, draftId)`. A refusal is 402 (no acceptable payment), 409 (`PAYMENT_ALREADY_USED`) or 503 (gate not onboarded, or GOV.UK Pay could not be asked: unreachable, a non-2xx including 404, or an unreadable body), as decision 11 states; a request never carries evidence.
6. One transaction: the case (`DeedPollService.createDeedPoll`, so it gets a reference, with its Fee reference set to the
   verified payment's GOV.UK Pay payment ID; see below), `deedpoll_citizen_submission`
   (V62: payment evidence, origin `Online`, draft-to-case link), the draft marked submitted, the confirmation row
   (V63), and the draft's evidence queued for the case: every `Staged` file moves to `Queued`, bound to the case and its
   field's document type, with one `Waiting` row in `deedpoll_citizen_evidence` (V66) and one `CITIZEN_EVIDENCE_QUEUED`
   event (the count only). Any failure rolls back all of it, leaving the files `Staged`; a replay queues nothing.
7. After commit, outside any transaction: the CCD link (`CcdLinkOnCreate`) and the confirmation drain. Neither changes
   the answer; a failure leaves the case persisted and the email owed.

Two simultaneous submits of one draft are serialised by the draft lock and create one case. Two drafts presenting one
payment are decided by the unique `payment_reference` index: the loser gets 409 `PAYMENT_ALREADY_USED` and rolls back whole.

## The case's Fee reference (plan 20261209, ADR-0015)

The case is created with `feeReference` set to `VerifiedPayment.paymentId`, the GOV.UK Pay payment ID the gate verified
(the stand-in's recorded reference outside production). It is written in the case's one create, with one audit event, not
created and then patched, and admin shows it as the Fee reference in the application tab's General section. It is not
the merchant reference (`DP-` plus 20 hex digits): that is a different value, the api's own replay key, kept in
`deedpoll_citizen_submission.payment_reference` and unchanged. A replay never touches the case.

**Read-only on an online case** (Steve, 2026-12-09; ADR-0015 in deed-poll-documentation). A case is online when a
`deedpoll_citizen_submission` row names it. On such a case a caseworker `PATCH` carrying `feeReference` with a value
different from the stored one, an explicit null included, is a 400 with a field error on `feeReference`, before anything
is written or audited; sending the stored value back is no change and is accepted, because admin's edit form sends every
rendered text field. Every other field saves as before. The case details carry a required `readOnlyFields` array,
`["feeReference", "citizenConsiderations", "citizenConsiderationDetails"]` on an online case and
`["citizenConsiderations", "citizenConsiderationDetails"]` otherwise (the court-consideration answers are read-only on
every case; see below), so admin draws the fields read-only from the api's own rule (`OnlineCaseFields`), never
restating it. Paper and admin-created cases are unchanged: staff type and edit their Fee
reference as before.

Applications submitted before this change keep an empty Fee reference: nothing is backfilled. They are still online
cases, so their Fee reference stays empty and read-only (an empty string over a null is a change and is refused).

Deploy order: this api before admin's read-only Fee reference, and admin's copied OpenAPI spec needs a refresh for
`readOnlyFields`. Admin must send the stored value back, or omit the key; a field it leaves out of the form must not be
turned into a null over a stored payment ID, which is a change and is refused.

## What the citizen asked the court to consider (plan 20261217, V69)

Steve, 2026-12-17, replacing the minor journey plan's decision 4 (guidance only). Section 5 of both routes asks "Is
there anything you want the court to consider?" (`/courtconsideration`) after the supporting documents and before the
declaration, with an optional upload (`/courtconsiderationdocuments`) when a reason is ticked. The answers, their
validation and refusals are in `docs/CITIZEN-ANSWER-MAPPING.md`; `CitizenApplicationCheck` applies them at payment start
and at submit alike. Submit writes two case columns, and nothing else ever does:

| `citizenConsiderations` (`varchar(32)[]`) | Meaning |
|---|---|
| NULL | never asked: a staff-created case, or an online case whose draft predates the question |
| `{}` | asked, and "No, there is nothing else" (`None`, which is never stored as a code) |
| a non-empty list | the ticked reasons, in the order `NonPublication`, `DomesticAbuse`, `SeparatedOrEstranged`, `DeclarantRequirementsNotMet`, `Other`: each the name of the `ReferralReason` member it stands for, so admin can pre-select the referral's reason |

`citizenConsiderationDetails` (`text`) is the citizen's "Tell us more": present only beside a non-empty list, 1 to
1,000 characters with a line break counted once (the referral notes cap, so it fits a referral's notes whole). V69's
CHECKs hold both rules: every element one of the five codes, and no details unless there is a reason.

- **Readable by staff only.** Both are on the case detail and `SavedCaseResponse`, not queryable or sortable, and on no
  summary or list. They are not on the judicial view (`JudicialApplicationView` is the business's narrow choice): the
  citizen's words reach a Master through the caseworker's referral notes, and any evidence through the case's
  readable documents, which the judicial view already serves.
- **Staff cannot write them, on any case.** A `POST /caseworker/cases` or `PATCH` body naming either, whatever its
  value (null and the stored value included), is a 400 on that field, and both are always in `readOnlyFields`. Admin
  must leave them out of every write body.
- **Audit.** `CASE_CREATED`'s value rows hold them as any field's value (case data, disposed with the case). No other
  audit row, log line, error or note carries the details or the codes.
- **Unchanged on purpose** (Steve, "flag only"). No referral is raised, and `referToMasterChoice`, `referralNotes`,
  `publishToLondonGazette`, `gazettePublication`, `gazetteDetails` and `urgency` are not set from these answers: the
  caseworker decides. Nothing is projected to CCD and the CCD definition is unchanged. The Gazette, MI, the citizen
  dashboard and the confirmation email do not change.
- **The evidence** is the fourth upload field, `courtconsiderationdocuments_multiupload_1`, filed as "Evidence for a
  request to the court" (`docs/CITIZEN-DOCUMENTS.md`). It is never required, and held files are queued at submit like
  any other, even beside `None`.
- **Deploy order: this api, then web.** Until web asks, drafts carry no answer, and an absent
  `courtconsideration_checkboxes_1` submits with NULL in both columns. **Follow-up:** once web has shipped and no draft
  in flight predates it, a separate change makes the answer required here too (web already requires it on its side).

## Retention

The draft-to-case link lives in `deedpoll_citizen_submission`, apart from the draft, so draft expiry and cleanup can
never lose it. It is kept for the case's life and removed with it (`ON DELETE CASCADE`, so application deletion clears
it). A replay therefore still answers after the draft has expired and been deleted.

## The payment seam

`PaymentGate` is the only thing that decides whether a submit proceeds. A real gate must confirm that the payment is
successful, is for exactly the fee the api expects, is in GBP, and is bound to this citizen and this draft.

`PaymentGateChoice` picks exactly one gate, failing closed (`docs/CITIZEN-PAYMENT.md`):

- `GovUkPayPaymentGate` (plan 20261208) is the real gate, chosen when `GOVUK_PAY_API_KEY` is set and the stand-in is not.
  At submit it reads the draft's newest payment from GOV.UK Pay and accepts it only when it has the stored id and
  reference, its status is `success` and its amount equals the fee frozen when it was started. A payment still in
  progress, failed, for another amount or another payment is 402; GOV.UK Pay unreachable or unreadable is 503.
- `NotOnboardedPaymentGate` is chosen with no key and no stand-in: every submit is refused with a citizen-safe 503 and
  nothing is written.
- `StandInPaymentGate` exists only while `CITIZEN_PAYMENT_STAND_IN=true`, and it beats a key. **It is now for tests and
  local runs only.** It reads a payment recorded for a (citizen, draft) pair in `StandInPayments` (memory, per pod), so
  there is no free-text reference a tester can use against someone else's draft. The case's payment evidence is flagged
  `payment_stand_in`. Nothing in the deployed service calls `StandInPayments.record`, so a deployed stand-in refuses
  every submit with 402. The chart sets it to `false` everywhere, and `DeploymentChartConformanceTest` fails any values file that changes
  that, so every non-prod environment uses the sandbox key.
- Prod stays off: creation is disabled and prod mounts no GOV.UK Pay key. Re-enabling needs Steve, the serial range
  deployed, a live key in prod's vault and Flux, and prod's return URL.

## The confirmation email

Its own ledger, `deedpoll_citizen_confirmation`, beside `deedpoll_master_email`; not `EmailTemplate`, so it is in no
case history, Email tab, selectable type or published spec. One row per case. It is sent to the correspondence email in
the draft's answers, read from the case at send time (the row holds no address), so a retry after a caseworker edits the case's email goes to the new address. Template id
`NOTIFY_TEMPLATE_CITIZEN_CONFIRMATION` (`DEED_POLL_PLACEHOLDER` until provisioned: the row is written `Skipped`, so
provisioning later never sends a backlog). Personalisation is `reference` and `applicant_name`. An unknown outcome is
never resent (ADR-0007). No case note is written for it.

The chart sets the non-prod template (`2569180c-…`, Steve, 2026-12-13); prod stays on the placeholder until prod's
Notify service has one. The template uses `((reference))` only: `applicant_name` is the new name, a child's on a
child's application, and the api leaves it out when a case has none, which Notify would refuse for a template that
names it. Its text:

> **Application received.** We have received your application to change your name by deed poll, and your payment.
> Your reference number is ((reference)). Keep this email. You will need your reference number if you contact us about
> your application. **What happens next.** We will check your application. If we need any more information, we will
> contact you at this email address.

A timer drains the ledger: `CITIZEN_CONFIRMATION_DRAIN_ENABLED` (default true, off in the Jenkins preview) every
`CITIZEN_CONFIRMATION_DRAIN_INTERVAL` (`PT1M`). The submit itself drains at most three rows on its own thread.

## What web must change

Pay before submitting (today web submits, then asks for the fee, then pays, against the mock), start and read the
payment through the api as `docs/CITIZEN-PAYMENT.md` describes, apply the same completeness check before sending the
citizen to pay (payment start now refuses an incomplete draft with the same 400, `docs/CITIZEN-PAYMENT.md`), and handle 400 (fields), 402 (no acceptable payment), 404 (unknown, expired or another citizen's draft), 409 `PAYMENT_ALREADY_USED`, and 503 (creation off, gate not onboarded, or GOV.UK Pay could not be asked). A replay answers 200.

## Still needed outside this repo

- deed-poll-web: the pay-then-submit order above and the payment return page.
- deed-poll-web: the court-consideration pages (its own plan), then this api's follow-up requiring the answer.
- deed-poll-admin: showing the court-consideration answers read-only, pre-filling a referral from them, and a
  refreshed copy of the spec for the two fields and `readOnlyFields`.
- GOV.UK Pay accounts, each environment's key in Key Vault, and the fee set by a Delivery Manager
  (`docs/CITIZEN-PAYMENT.md`, *What Steve must supply*); admin's field for the fee.
- The Notify template text and its id in each environment's flux.
