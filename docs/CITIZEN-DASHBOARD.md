# Citizen dashboard (api half)

Plan `docs/plans/completed/20261214-citizen-3a-api-dashboard.md` (Steve, 2026-12-14). A signed-in citizen sees their applications
and the status of each on deed-poll-web's "Your applications" page (phase 3b, a web plan). The api computes the whole
view model, so web decides nothing about status.

## The wire contract

`GET /citizen/applications[?include=submitted]` is one operation, behind the citizen chain (S2S `deed_poll_web` plus the
citizen's bearer) and the `citizen-draft-read` rate-limit bucket.

- **No `include`**: the caller's unsubmitted, unexpired drafts (at most 10), as before the dashboard, with the new
  properties added. Existing properties keep their names, types and meaning.
- **`include=submitted`**: those drafts and the caller's submitted applications, at most 100, from V62's
  `deedpoll_citizen_submission` joined to the **live, unfenced** case. A case with a pending deletion request is absent,
  and comes back if the request is restored. A deleted case is absent for good (its submission row cascades away).
- **Any other value of `include`** is 400 naming `include`.
- **Order**: newest first by `coalesce(updated_at, submitted_at)`, then `id`.

Each item:

| Property | Draft | Submitted application |
|---|---|---|
| `id` | the draft id | the draft id (submit is addressed by it too) |
| `kind` | `journeytype_radios_1`: `Adult` is `adult`, `Minor` is `minor`, anything else null | the case's type: `minor` when `DeedPollValidation.isMinor`, null with no type or `Unknown`, else `adult` |
| `title` | `minorsnewname_text_1..3` when `journeytype_radios_1` is `Minor`, else `ajnewname_text_1..3` (each only when a JSON string), joined with single spaces, blanks skipped; null if none | the case's new forename, middle name and surname, the same way |
| `status` | `IN_PROGRESS` | see the table below |
| `action` | `CONTINUE` (also when a payment is started or taken: start is idempotent per draft) | `NONE` |
| `started_at` | the draft's `created_at` | the same, or null once the draft has expired |
| `updated_at`, `expires_at` | as before | null |
| `submitted_at`, `reference` | null | the submission's |
| `deletable` | not `HOLDS_MONEY` on the stored payment statuses | false |
| `paid` | the latest payment's stored status is `success` | false |
| `next_step` | null | null or `{usual_days, longer_than_usual}`; see "How long the next step usually takes" |

`deletable` and `paid` come from stored statuses only. The list never calls GOV.UK Pay, so both are display hints and
never evidence. Nothing else reaches the citizen: no case id, CCD reference, note, referral, Master or caseworker name,
document, Gazette state, fee reference or payment id. `ApplicationSummaryResponse.from` builds each item field by field,
and `CitizenDashboardListTest` proves this with a case whose every internal field is set.

## Statuses

`CitizenApplicationStatus`, mapped only in `CitizenStatuses.of` from the stored `state` (which `CaseState` derives on
every write) and `awaitingConfirmationSince`. The rows are checked first to last:

| Wire value | Web shows | From |
|---|---|---|
| `IN_PROGRESS` | In progress | an unsubmitted draft |
| `CONFIRMATION_NEEDED` | We need you to confirm | `awaitingConfirmationSince` is set |
| `MORE_INFORMATION_NEEDED` | We need more information | `AwaitingFurtherDocs` |
| `RECEIVED` | Received | `Received` or `ReadyForMaster` |
| `BEING_CONSIDERED` | Being considered | `ReferredToMaster` |
| `SIGNATURE_NEEDED` | Sign and return your deed poll | `AwaitingSignature` |
| `BEING_ENROLLED` | Being enrolled | `AwaitingEnrolment` |
| `ENROLLED` | Enrolled | `Enroled` |
| `RETURNED` | Returned | `Returned` without a confirmation wait |

There is no date comparison. A further-documents request after Ready for Master reads `RECEIVED`, and `ReferredToMaster`
reads `BEING_CONSIDERED` after the Master's decision until a signature is requested. The `switch` is exhaustive with no
`default`, so a new `DeedPollState` fails to compile until somebody chooses its citizen status. Never rename a member.

## How long the next step usually takes

Plan `docs/plans/20261214-citizen-4a-api-next-step-timing.md` (Steve, 2026-12-14). `next_step` is null or
`{ "usual_days": N, "longer_than_usual": bool }`. It carries no count, no percentile other than the median, and no date.

**The figure** is the median the staff management information dashboard already computes for K2 (`StageInterval`,
`percentile_cont(0.5)`). `domain/mi/StageTimings` reads it per interval, over intervals that **ended in the last 90 days**
(end date in `[today - 90, today]`, `Europe/London`). Its query shares the `spans` SQL with the staff stage durations in
`ManagementInformationRepository`, so the two cannot drift. Fenced cases and negative intervals are left out, as K2
leaves them out. Migrated cases are included. It is an internal aggregate with no endpoint, and **its count is never
published**, because that is the court's throughput.

**The rule**, stated once in `CitizenNextSteps.intervalFor`. A step has a usual length only where a K2 interval ends
where the citizen's step ends:

| Citizen status, with the case's stored state | Interval | The step started on |
|---|---|---|
| `RECEIVED` while the state is `Received` (not `ReadyForMaster`) | `RECEIVED_TO_READY_FOR_MASTER` | `dateReceived` |
| `BEING_ENROLLED` | `SIGNATURE_RECEIVED_TO_ENROLED` | `signaturerecieveddate` |
| everything else, every draft | none | — |

Both switches are exhaustive, so a new status or interval does not compile until somebody classifies it.
`CitizenNextStepsTest` walks every `DeedPollState`.

- `usual_days` is the median in whole calendar days, **rounded up**, and at least 1 (4.5 is 5, and 0 is 1).
- `longer_than_usual` is true when the calendar days since the step started (today in `Europe/London` minus the start
  date) **exceed** `usual_days`. Equal is false.
- `next_step` is null when the rule gives no interval, the start date is null, the step's figure has fewer than the
  threshold's intervals or a null median, or the aggregate failed.

**The threshold** is `deedpoll.citizen.timing.min-intervals` (`CITIZEN_TIMING_MIN_INTERVALS`, default 20, 1 to 10000).
Start-up fails outside that range. The chart does not set it.

**The cache** holds the figures for an hour per pod, with no lock, so concurrent first readers may each compute once.
The query runs in its own read-only repeatable-read transaction, with `MiStatementTimeout` applied first. **A failure
never fails the dashboard**: the list answers with every `next_step` null, one WARN names only the exception class, and
the failure is cached for a minute, after which the next request tries again. A list with no line that could carry a
figure never runs the query.

**What web (phase 4b) shows**: when `longer_than_usual` is false, how long the step usually takes, from `usual_days`.
When it is true, "This is taking longer than usual." with no number. When `next_step` is null, nothing.

## Delete

`DELETE /citizen/applications/{id}` never removes a draft that may hold money. A draft whose payment was taken, may
still be taken, or could not be checked with GOV.UK Pay gets a 409 `DraftError` with code `HOLDS_PAYMENT` and the words
"This application has a payment and cannot be deleted". There is no 503 for this. A submitted application is a 404, as
before. The full order is in `docs/CITIZEN-PAYMENT.md` ("Money taken never loses its draft").

## What web (phase 3b) must do

- Call the list with `include=submitted` for the dashboard. Keep the sign-in resume on the default list, or filter it
  to `status == IN_PROGRESS`, because a submitted entry must not be resumed.
- Show `status` by the table's wording, and offer an action only from `action`: `CONTINUE` resumes the journey and
  `NONE` offers nothing. There is no view or pay action.
- Offer Delete only when `deletable` is true, and still handle 409 `HOLDS_PAYMENT`, since the stored status may be
  stale. Show `paid` as a hint only.
- Treat every nullable property as nullable: `kind`, `title`, `started_at`, `updated_at`, `expires_at`,
  `submitted_at`, `reference`, `next_step`.
- Refresh its copy of the api's OpenAPI spec.

## Deploy order

This api first. The default list is unchanged apart from the added properties, so today's web resume keeps working.
Web's dashboard (phase 3b) follows, and is the first caller of `include=submitted`. `next_step` (phase 4a) is an added,
nullable property, so it too deploys before web's phase 4b, which shows it.
