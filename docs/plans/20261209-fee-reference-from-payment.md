# Plan: record the GOV.UK Pay payment ID as the case's Fee reference

## Overview

Steve (2026-12-09): on the application tab, in the General section, the **GOV.UK Pay payment ID** shows in the **Fee
reference** field. Admin already draws that field from the case's `feeReference` column (`FormFields`, `DeedPollFields`,
`SavedCaseResponse`, `CaseDetailResponse` all carry it), so this is an api-only change: when a citizen's application is
submitted, write the verified payment's GOV.UK Pay payment ID into `feeReference` on the case created in the same
transaction. No admin change, no migration, no new field.

Today a successful submit stores the payment evidence in `deedpoll_citizen_submission` and leaves `feeReference` null.
`VerifiedPayment.reference` is the api-generated **merchant** reference, kept as the replay key (`paymentUsed`), not the
GOV.UK Pay payment ID, which the gate holds as `PaymentRow.govukPaymentId()`. The merchant reference stays exactly as it is.

**Out of scope:** admin, web, any other case field (`refundAmount`, `refundReference`, `dateOfRefund`), showing the fee to a
Master (`JudicialApplicationView` omits `feeReference` and stays so), and backfilling any case.

## Context

- `domain/citizen/VerifiedPayment` (record: `reference`, `amountPence`, `currency`, `takenAt`, `standIn`; logs only
  `lastFour()`), built by `GovUkPayPaymentGate.verify` (`row.reference()`) and `StandInPaymentGate.verify`
  (`recorded.reference()`).
- `domain/citizen/CitizenSubmitService.persist` builds the case with `deedPolls.createDeedPoll(patch, WriteContext)`, where
  `patch` comes from `CitizenApplicationMapper` before the gate is asked about payment. `feeReference` is a writable case column
  (`DeedPollFields` writer, `DeedPollSchemas` `optionalText`), so a patch carrying it needs nothing new.
- `repository/CitizenPaymentRepository.PaymentRow` has `govukPaymentId()`, non-null by the time `verify` reads GOV.UK Pay with
  it; the stand-in's `Recorded` has only a reference.
- `VerifiedPayment` is constructed in four places: the two gates and two tests in `PaymentGateTest`.
- The payment ID is evidence, not a secret, but the existing rule stands: a log line carries at most its last four
  characters (`lastFour`), and `VerifiedPayment.toString()` never prints it.
- Validation rules for this repository are in `CLAUDE.md`; test in `CitizenSubmitServiceTest` and the submit controller tests
  that already drive a paid submit.

## Decisions (implement these, do not revisit)

1. **The value is GOV.UK Pay's payment ID** (Steve, 2026-12-09), not the merchant reference. For the stand-in, which has no
   GOV.UK Pay ID, it is the stand-in's recorded reference, so a non-production case shows something and a test can pin it.
2. **`VerifiedPayment` gains a `paymentId` component** (non-blank, validated like `reference`), set by each gate. It stays out
   of `toString()`; `lastFour()` is unchanged and `paymentIdLastFour()` is not needed because nothing logs it.
3. **The patch is completed in `persist`, after the gate answers and before `createDeedPoll`**, so the case is created with
   `feeReference` in one write and one audit event, never created and patched. `CitizenApplicationMapper` is not told about
   payments: `DeedPollPatch` is mutable (`set`, `copy`), so pass `patch.copy().set("feeReference", payment.paymentId())` to
   `createDeedPoll`, leaving the checked patch untouched. `feeReference` is in `DeedPollFields`' writers, so `createDeedPoll`
   keeps it; its create defaults and gates do not touch it.
4. **A replay changes nothing**: the replay path returns the earlier submission and never touches the case.
5. **No other writer sets it**: a case created in the admin or a paper case keeps whatever staff type. Do not make the column
   read-only for staff.
6. **Length**: `deedpoll_citizen_payment.govuk_payment_id` is checked to 1 to 255 characters and the case column is `text`, so
   there is no truncation to handle.

## Development Approach

- One task at a time, commit after each, run the validation commands in the foreground.

## Validation Commands

Run from this repository root, in the foreground, one at a time. They must be green after every task.

```bash
flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

(`checkstyle.sh` must print `checkstyle: OK`. Run with `TESTCONTAINERS_RYUK_DISABLED=true JAVA_TOOL_OPTIONS=-XX:UseSVE=0`.)

## Implementation Steps

### Task 1: Carry the payment ID and write it to the case
- [ ] Add `paymentId` to `VerifiedPayment` (validated, kept out of `toString`), set in `GovUkPayPaymentGate` from
  `row.govukPaymentId()` and in `StandInPaymentGate` from the recorded reference; fix every construction site and test.
- [ ] In `CitizenSubmitService.persist`, create the case with `feeReference` set to `payment.paymentId()` (decision 3).
- [ ] Tests: a paid submit through the real service creates a case whose `feeReference` equals the payment ID (GOV.UK Pay
  gate) and the recorded reference (stand-in); the merchant reference is still what `paymentUsed` and the submission row hold;
  a replay leaves `feeReference` unchanged; a refused or unavailable payment creates no case; no log line holds more than the last
  four characters of the ID (extend the existing log test if there is one).
- [ ] Check an existing case-detail test or add one: the case detail response for such a case carries `feeReference`.

### Task 2: Docs
- [ ] `docs/CITIZEN-PAYMENT.md` and `docs/CITIZEN-SUBMIT.md`: the case's Fee reference is the GOV.UK Pay payment ID, written at
  submit, shown in admin's General section; `docs/CITIZEN-ANSWER-MAPPING.md` (a row saying `feeReference` comes from the
  payment, not from an answer); `CLAUDE.md` where the submit's writes are listed. Say plainly that the merchant
  reference is a different value, kept in the submission row.

## Success criteria

- A citizen's paid application creates a case whose Fee reference is the GOV.UK Pay payment ID, with admin needing no change.
- Nothing about replay, the merchant-reference replay key, or logging rules changes.
- Every validation command is green.
