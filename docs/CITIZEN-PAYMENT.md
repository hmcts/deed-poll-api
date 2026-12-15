# Citizen payment through GOV.UK Pay

Plan `docs/plans/completed/20261208-govuk-pay-gateway.md` (Steve, 2026-12-08). A citizen's fee is taken through **GOV.UK Pay
directly**. Deed poll does not onboard to CFT Fees & Pay (`ccpay-payment-app`), which supersedes
`docs/plans/fees-and-pay-1-ways-to-pay-card.md`. The api holds the GOV.UK Pay API key, and deed-poll-web holds none.
There is no webhook: the api asks GOV.UK Pay itself whenever it needs to know.

## The flow

1. The citizen completes their draft. Web should apply the submit completeness check before sending them to pay
   (`docs/CITIZEN-SUBMIT.md`). The api now enforces it too: see *A draft submit would refuse is refused at start*.
2. Web calls `POST /citizen/applications/{id}/payment` with no body. The api reads the Delivery Manager's fee, freezes
   it onto a new `deedpoll_citizen_payment` row (V65), creates the payment at GOV.UK Pay and answers `201` with
   `nextUrl`. Web redirects the citizen there.
3. GOV.UK Pay sends the citizen back to `CITIZEN_PAYMENT_RETURN_URL` + `/{draftId}`, deed-poll-web's return page. The api
   builds that URL from configuration and never from a request, so there is no open redirect.
4. The return page calls `GET /citizen/applications/{id}/payment`. The api asks GOV.UK Pay and answers `state` (GOV.UK
   Pay's `state.status`, or `not_started`), `amountPence`, and `nextUrl` while the payment can still be paid.
5. Web calls `POST /citizen/applications/{id}/submit`. `GovUkPayPaymentGate` reads the payment from GOV.UK Pay again and
   lets the submit go ahead only if all of these hold: GOV.UK Pay's answer has the stored payment id and the stored
   reference, its status is `success`, and its amount equals the frozen `amount_pence`. The status the api stored is a
   convenience and is never evidence.

### Start is idempotent per draft

| The draft's newest payment, as GOV.UK Pay reports it now | Start answers |
|---|---|
| none | `201`, a new payment |
| not finished (`created`, `started`, `submitted`, `capturable`) | `200` with that payment's `nextUrl`; nothing is created |
| `success` | `200`, `state: success`, no `nextUrl`; nothing is created |
| `failed`, `cancelled`, `error` (an expired link is `failed`) | `201`, a new payment replaces it |
| a status the api does not know, not finished | `200` with that payment's `nextUrl`; nothing is created |
| any other status reported finished (an unknown one, or `created`, `started`, `submitted`, `capturable`) | `503`, because it cannot be told apart from money taken; nothing is created |

Before calling GOV.UK Pay, a start commits a claim row (status `creating`, no GOV.UK Pay id). V65 allows one claim per
draft, and a claim is refused while the draft holds a payment that has not ended unpaid, so two starts at the same
moment cannot take two payments: the second one gets `503`. The fee and the return URL are read only when a payment is
created, so a paid or in-progress draft is answered even if either is unset. A create is **never
retried**. If GOV.UK Pay fails, the claim becomes `not_created` and the citizen was never given anywhere to pay. If
GOV.UK Pay's new payment comes back finished or with no `next_url`, it is still recorded (one WARN names its last four
characters) and the start is `503`; a later start asks GOV.UK Pay about it, and replaces it only once it has ended
unpaid, so a payment that might have taken money is never replaced. A recorded payment in progress with no `next_url`
is also `503`. If
GOV.UK Pay answered but the id could not be recorded, the payment is left as an orphan: it has no reference in the api,
is unpaid and expires. One WARN names its last four characters. A claim older than two minutes is treated as
abandoned, by the next start of any draft or by draft expiry, which abandons every such claim before it runs. The
claim itself is written only while the draft is still the citizen's, unexpired and unsubmitted, so a start that races
the draft's deletion, expiry or submit creates nothing. The claim reads the draft `FOR SHARE`, and expiry locks its
candidates in one statement and re-checks them for money in a second, so a claim that commits while an expiry run is
under way is either seen by that re-check or finds its draft already gone.

The reference sent to GOV.UK Pay is `DP-` followed by 20 random hex digits. It contains nothing of the citizen, the
draft or the case. The description is the fixed `Deed poll application fee`. No email is sent to GOV.UK Pay.

### A draft submit would refuse is refused at start

Plan `docs/plans/20261213-citizen-representative-branches.md`, decision 6. Before this, a citizen could pay for a draft
that submit then refused with 400, leaving money taken and no case (an operator refund). Now, on the one path that would
create a payment (no payment yet, or the newest one ended unpaid), start runs submit's own check
(`CitizenApplicationCheck`: the answer mapping and the completeness rules, received today in London, and since plan
20261214-citizen-5a the required evidence: a live supporting document, on the adult on-behalf branch the adult consent
letter, and since plan 20261214-citizen-minor-journey, for a minor aged 16 or 17 on the day received, the minor's consent
letter, `docs/CITIZEN-DOCUMENTS.md`) first. A married minor, one aged 18 or over, or a future date of birth is refused
here too. A minor who turns 18 between payment start and submit is refused at submit after paying
(`docs/CITIZEN-SUBMIT.md`). A refusal is
submit's `400` body (`{error, errors:[{field,message}]}`, journey field names only, never a value), after the draft is
found and owned and GOV.UK Pay is known to be the chosen gate (otherwise start is `503` first), and before any claim
row for this draft, fee read or GOV.UK Pay call, so nothing is created for it and nothing audited. (The routine
abandonment of stale claims, any draft's, still runs ahead of the check.) A draft
whose payment is in progress or already `success` is answered as the table above says whatever its answers now say, so
its return page can still submit; submit reports any problem itself.

The claim requires the draft's revision to be the one the check read, under the claim's share lock, so a save that
commits between the check and the claim refuses the start (503; the citizen starts again and the new answers are
checked). The draft stays editable after a payment starts (a save checks only the owner and the revision), so a save
made on the payment page or after paying, or a file removed after paying, can still leave a paid draft that submit
refuses; preventing that would need
drafts frozen once a payment exists, which no plan has decided.

### Responses

| Route | Answers |
|---|---|
| `POST …/payment` | `201` created, `200` existing (in progress or paid), `400` a draft submit would refuse, before anything is created (fields only, as submit's), `401`/`403` as every citizen route, `404` another citizen's, expired, submitted or unknown draft, `503` no fee set, no key, no return URL, GOV.UK Pay unreachable, or another start in flight |
| `GET …/payment` | `200`, `401`/`403`, `404` as above, `503` no key or GOV.UK Pay unreachable |
| `POST …/submit` | as `docs/CITIZEN-SUBMIT.md`. Every gate refusal is `402` with fixed words (no payment, still in progress, not successful, wrong amount, another payment). GOV.UK Pay unreachable, a non-2xx (a `404` included, because it means the key changed, not that nobody paid) or an unreadable body is `503` |

`409` is never used by the payment routes. Every `503` body carries the same sentence, and the reason goes only to the
log, in fixed prose. Every answer is `Cache-Control: no-store`. Both payment routes are on `citizenFilterChain` (S2S
plus the citizen's bearer). Starting a payment counts against `citizen-draft-write` and reading one against
`citizen-draft-read` (`docs/RATE-LIMITS.md`). Starting a payment is audited as `CITIZEN_PAYMENT_STARTED` under
`AuditActor.citizen(uid)`, with the field name and the amount in pence only.

The gate reads a second time only when the first read got no answer or a 5xx. A start or a status read never retries.

## The fee setting

`feeAmountPence` is a Delivery Manager process setting (V64, `MANAGE_PROCESS_CONFIG`): whole pence, 1 to 100,000,
**NULL until a Delivery Manager sets it**. Nothing in this repo invents an amount. It is optional on
`PUT /caseworker/process-settings`, revision-checked, and each change writes a `deedpoll_process_settings_change` row.
It is read at each start with no cache. While it is NULL, every start answers `503` and nothing is created at GOV.UK
Pay.

A change applies only to payments started after it. Each payment keeps the amount it was started with, and the gate
compares GOV.UK Pay's amount with that frozen amount, never with the current setting. So a change never fails a
payment already in progress and never lets a citizen pay less than the fee.

## Keys, sandbox and live

| Variable | Default | Where it comes from |
|---|---|---|
| `GOVUK_PAY_API_KEY` | empty | the vault secret `govuk-pay-api-key` in `deed-poll-{env}`, mounted by the chart's `keyVaults` |
| `GOVUK_PAY_URL` | `https://publicapi.payments.service.gov.uk` | the chart, the same everywhere |
| `CITIZEN_PAYMENT_RETURN_URL` | empty | the chart: `https://deed-poll-web.{env}.platform.hmcts.net/payment-return`, empty in prod |
| `GOVUK_PAY_CONNECT_TIMEOUT` / `GOVUK_PAY_READ_TIMEOUT` | `PT5S` / `PT10S` | bounded at start-up to 1–10 s and 1–30 s |

Sandbox and live use the same URL. **The key chooses the account**: a sandbox account's key in AAT, demo and ithc
(and so the Jenkins preview), and a live account's key in prod. The key is never logged, audited, put in an error or
printed by `toString`, and neither is `nextUrl`, a GOV.UK Pay response body, the citizen's `uid` or email. A payment id
appears in logs and errors only as its last four characters. The exception is the case's own Fee reference: once the id
is the case's `feeReference` it is case data, published on the case and held in full in `CASE_CREATED`'s audit values
(see *The case's Fee reference* below).

**Which gate is live** is decided by `PaymentGateChoice`, failing closed:

1. `StandInPaymentGate`, only when `CITIZEN_PAYMENT_STAND_IN` is exactly `true`;
2. otherwise `GovUkPayPaymentGate`, when `GOVUK_PAY_API_KEY` is not blank;
3. otherwise `NotOnboardedPaymentGate`, which refuses every submit with `503`.

A blank key never selects the real gate, and without a key the client sends nothing. The stand-in is meant for tests
and local runs. Nothing in a deployed pod records a stand-in payment, so a deployed stand-in would refuse every submit
with `402`. **The chart sets the stand-in to false in every environment** (Steve, 2026-12-09), so AAT, the previews, demo
and ithc choose GOV.UK Pay from the sandbox key. While the stand-in is chosen, starting or reading a payment is `503` too
(`CitizenPaymentService`), so nobody can pay the sandbox for a submit that would refuse it.

**The vault secret must exist before this chart version (0.0.42) deploys.** The chart mounts `govuk-pay-api-key` in
AAT, demo and ithc, and a vault without it fails the deploy. No Terraform owns the secret: Steve creates it in GOV.UK
Pay and writes it to each vault. Prod's Flux restates the `keyVaults` list without it, so prod mounts no key and its
gate stays fail-closed. Going live in prod needs a live key in `deed-poll-prod`, prod's Flux list naming it, prod's
return URL agreed, and `CASE_CREATION_ENABLED` re-enabled by Steve.

## The case's Fee reference

At submit the case's `feeReference` is set to the GOV.UK Pay payment ID the gate verified (`VerifiedPayment.paymentId`,
from `govuk_payment_id`), and admin shows it as the Fee reference in the application tab's General section. That is
GOV.UK Pay's own id, not the merchant reference: the random `DP-` reference stays the replay key and is kept in
`deedpoll_citizen_submission.payment_reference`. The id is evidence rather than a secret, but the logging rule stands:
`VerifiedPayment.toString` omits it and a log line carries at most its last four. As the case's Fee reference it is case
data, so the case's `CASE_CREATED` audit values hold it in full, disposed with the case like every field value. Staff cannot change it on an online case,
and the case details list it in `readOnlyFields` (ADR-0015; `docs/CITIZEN-SUBMIT.md`). Cases submitted before this change
keep an empty Fee reference; nothing is backfilled.

## Money taken never loses its draft

`CitizenDraftExpiry` does not delete an unsubmitted draft whose payment is `success`, or not known to have ended
unpaid (anything other than `not_created`, `failed`, `cancelled`, `error`). Each run first asks GOV.UK Pay about up to
25 such payments for expired drafts (`ExpiredDraftPayments.refresh`), least recently asked first, so that payments which
keep answering a 404 or the same status cannot hold the head of the queue, and so a draft holding an abandoned payment is freed
once GOV.UK Pay reports that payment ended unpaid. Without a key nothing is asked, and those drafts are kept until a
key is configured. Each run ends with one WARN giving how many expired, never-submitted drafts are kept because their
payment succeeded. That WARN is the signal to run the query below. It is not an alert design.

**The citizen's own delete honours the same rule** (plan 20261214, decision 5). `DELETE /citizen/applications/{id}`
(`CitizenDraftService.delete`) runs outside any transaction and, after the owner-scoped 404 check, abandons stale claims
and then, if the draft's latest payment has a GOV.UK Pay id and has not ended unpaid, asks GOV.UK Pay once for it. It
records the answer only when `answeredBy` matches the stored id and reference, as `ExpiredDraftPayments` does. Then, in one
short transaction, it locks the draft `FOR UPDATE` and deletes it `AND NOT HOLDS_MONEY`. That condition is asked again
after the lock, because a payment claim holds the draft `FOR SHARE`, so a claim that commits while the delete waits is
seen. A draft that still holds money is a 409 `HOLDS_PAYMENT` ("This application has a payment and cannot be deleted"),
with nothing changed and nothing audited. A read that fails, a mismatched answer or no key configured all leave the
stored status, and so they refuse: a delete never follows a failed read, and there is no 503. The list's `deletable` is
the same `HOLDS_MONEY` expression on stored statuses only, so it is a hint and the delete can still refuse.

`deedpoll_citizen_payment` has no foreign key to the draft. A draft deleted by its citizen (only once no payment holds
money) or by application deletion therefore leaves its payments behind. The row holds no answer content: the owner `uid`, the draft id, the random
reference, the GOV.UK Pay id, the frozen amount and the status last seen.

**A payment does not extend its draft.** A draft whose payment succeeds after, or shortly before, its `expires_at` is
kept by expiry but can no longer be read, paid for or submitted: every citizen route answers `404` for an expired
draft. Such a draft is counted in the WARN above and found by the query below; it is resolved by the operator (a
refund, or the application taken another way), not by the citizen.

### Operator query: money taken with no submitted case

```sql
-- Payments GOV.UK Pay was last seen to report successful, for which no submission records the payment.
-- draft_deleted = true: the citizen deleted the draft (before plan 20261214 a paid draft could be deleted; since, only
-- a draft whose payment had ended unpaid), or (after a submit) a Delivery Manager deleted the case, whose submission
-- row went with it (V62, ON DELETE CASCADE).
SELECT p.id,
       right(p.govuk_payment_id, 4) AS payment_last_four,
       p.reference,                  -- search GOV.UK Pay's admin tool by this
       p.amount_pence,
       p.created_at,
       p.updated_at                  AS status_seen_at,
       a.expires_at                  AS draft_expires_at,
       (a.id IS NULL)                AS draft_deleted
  FROM deedpoll_citizen_payment p
  LEFT JOIN deedpoll_citizen_application a ON a.id = p.draft_id AND a.owner_uid = p.owner_uid
 WHERE p.status = 'success'
   AND NOT EXISTS (SELECT 1 FROM deedpoll_citizen_submission s WHERE s.payment_reference = p.reference)
 ORDER BY p.created_at;
```

The stored status is only the last one seen. A payment the citizen completed but never returned from still reads
`created` or `started` until the next start, status read, submit or expiry refresh. To include those, replace
`p.status = 'success'` with `p.status NOT IN ('not_created', 'failed', 'cancelled', 'error')` and check each row in GOV.UK
Pay's admin tool by its reference. Never put the `owner_uid` in a ticket or a log. A refund is done in GOV.UK Pay's admin
tool, and this service has no refund path.

## What web must build

- Start a payment with `POST /citizen/applications/{id}/payment` after its own completeness check, handle its `400` by
  showing the named fields' pages (nothing was charged), and redirect to
  `nextUrl` on `201`, or on `200` when `nextUrl` is present. A `200` with `state: success` means go straight to submit.
- A return page at `/payment-return/{draftId}`, the path the chart's return URL names (web's own `PAYMENT_RETURN_PATH`, Steve 2026-12-10). It calls
  `GET …/payment` and then either submits (`success`), offers to pay again (`failed`, `cancelled`, `error`) or waits
  (not finished).
- Submit after payment, and handle `402` (not paid yet, or not acceptable) and `503`, as `docs/CITIZEN-SUBMIT.md` lists.
- Never log, store or forward `nextUrl`. Remove the in-memory payment mock.
- Offer Delete only when the list's `deletable` is true, and still handle `409 HOLDS_PAYMENT` on
  `DELETE /citizen/applications/{id}`, because the stored status may be stale (`docs/CITIZEN-DASHBOARD.md`).

## What admin must build

A field for `feeAmountPence` on the Delivery Manager's process settings screen. It is shown in pounds and pence, sent
in pence (1 to 100,000), optional on the PUT, and NULL until set. Admin's copy of the api spec needs a refresh.

## What Steve must supply

- A GOV.UK Pay service with a sandbox account for AAT, demo and ithc, and later a live account for prod.
- Each account's API key as the secret `govuk-pay-api-key` in `deed-poll-aat`, `deed-poll-demo` and `deed-poll-ithc`
  before chart 0.0.42 deploys there. For prod: the vault secret, then a Flux change adding it to prod's `keyVaults`
  list.
- The fee, set through the Delivery Manager's process settings once admin's screen exists (or the PUT directly).
- The sandbox key in `deed-poll-aat`, `-demo` and `-ithc` as `govuk-pay-api-key` (one key may serve all three) before this
  chart version deploys there; a vault without it fails the deploy.
- Prod's citizen host for `CITIZEN_PAYMENT_RETURN_URL`.
