# Citizen dashboard (api half)

Plan `docs/plans/20261214-citizen-3a-api-dashboard.md` (Steve, 2026-12-14). A signed-in citizen sees their applications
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
| `title` | `ajnewname_text_1..3`, joined with single spaces, blanks skipped; null if none | the case's new forename, middle name and surname, the same way |
| `status` | `IN_PROGRESS` | see the table below |
| `action` | `CONTINUE` (also when a payment is started or taken: start is idempotent per draft) | `NONE` |
| `started_at` | the draft's `created_at` | the same, or null once the draft has expired |
| `updated_at`, `expires_at` | as before | null |
| `submitted_at`, `reference` | null | the submission's |
| `deletable` | not `HOLDS_MONEY` on the stored payment statuses | false |
| `paid` | the latest payment's stored status is `success` | false |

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
  `submitted_at`, `reference`.
- Refresh its copy of the api's OpenAPI spec.

## Deploy order

This api first. The default list is unchanged apart from the added properties, so today's web resume keeps working.
Web's dashboard (phase 3b) follows, and is the first caller of `include=submitted`.
