# Plan: a Team leader can read the recipient a resend would go to

## Overview

ADR-0013 lets a Team leader or Delivery Manager (`ACCESS_GAZETTE`) resend a Sent Gazette batch, and the resend is refused
`RECIPIENT_CHANGED` unless the caller names the recipient **revision** they saw. The only read that returns the current
recipient and revision is `GET /caseworker/gazette-settings`, which needs `ACCESS_GAZETTE` **and** `MANAGE_PROCESS_CONFIG`:
Delivery Managers only. So the admin's confirmation page cannot be built for a Team leader (found by the admin's ralphex run,
2026-12-04; Steve chose this fix, option 1).

This adds one read, `GET /caseworker/gazette-notices/{batchId}/resend-recipient`, behind `ACCESS_GAZETTE` alone. It shows a
Team leader the address a resend would go to and the revision to send back, exactly as the Gazette preview already shows the
address (and revision) to anyone who can send a batch. It changes nothing and widens no existing route.

## Context

- The resend: `domain/gazette/GazetteResends.java` (`admit` compares `settings.revision()` to the caller's and refuses
  `RECIPIENT_CHANGED`), `api/caseworker/controller/CaseworkerGazetteRequestsController.java` (the three resend operations, `gazetteCaller()`).
- The reads of a batch's resends: `domain/gazette/GazetteResendStatuses.java` (read-only, `REPEATABLE_READ`, `ACCESS_GAZETTE` checked first,
  unknown batch is `NotFoundError("Gazette batch not found")` through `resends.batchExists`).
- How the preview reads the recipient without a lock: `domain/gazette/GazettePreviews.java` line ~39, `settings.read(false)` on
  `repository/GazetteSettingsRepository.java`; `GazetteSettings` has `recipientEmail()` (nullable) and `revision()`.
- DTO precedent: `api/caseworker/dto/GazettePreviewResponse.java`, `GazetteResendsResponse.java`.
- Tests: `src/test/.../api/caseworker/controller/CaseworkerGazetteControllerTest.java` (the controller, its roles and its published
  schemas), `src/test/.../domain/gazette/GazetteResendsTest.java` (Postgres), `src/integrationTest/.../openapi/OpenAPIPublisherTest.java`
  (line ~951 lists the Gazette paths it expects published).
- Docs that count operations: `CLAUDE.md` (the layout block's "8 Gazette preview/request/status/member/resend operations" line and the
  Gazette paragraph), `README.md` ("eleven Gazette operations", "All eleven Gazette HTTP operations"), `docs/STAFF-ROLE-RELEASE.md`.
  Read the current wording of each and change the number only where it counts Gazette operations.
- Read `CLAUDE.md` first, in particular "Staff permissions" and the Gazette paragraph under "Conventions worth knowing".

## Decisions (implement these, do not revisit)

1. **The operation**: `getGazetteResendRecipient`, `GET /caseworker/gazette-notices/{batchId}/resend-recipient`, in
   `CaseworkerGazetteRequestsController`, `ACCESS_GAZETTE` (Team leader or Delivery Manager; a caseworker is 403, checked before anything is read).
2. **The answer**: 200 `GazetteResendRecipientResponse` with `recipientEmail` (string, **nullable**: null when no recipient is saved) and
   `recipientRevision` (integer, the saved revision). Nothing else: no batch facts, no settings history, no names.
3. **Unknown batch** is the same 404 `GazetteResendStatuses.list` gives (`Gazette batch not found`); a legacy batch that exists is a 200.
   The read does **not** depend on the batch's state: the admin decides what to offer, and `admit` still refuses everything it refuses today.
4. **Read-only, unaudited, no lock**: it reads `settings.read(false)` inside `GazetteResendStatuses`'s own read-only transaction, writes nothing,
   records no audit event (the preview, which shows the same two values, records none) and takes no rate-limit bucket (no Gazette read has one).
   Add it to `GazetteResendStatuses` as `recipient(CurrentUser caller, UUID batchId)` returning a new domain record `GazetteResendRecipient`.
5. **The email is never logged or put in an error.**
6. **No change to `GET /caseworker/gazette-settings`, to the resend POST, to its refusals, or to any role or capability.**
7. The revision this returns is the one `admit` compares: a test proves a resend admitted with the returned revision succeeds and one with the
   previous revision after a settings change is `RECIPIENT_CHANGED`.

## Development Approach

- One task at a time, in order. Commit after each with a message naming it. Tests first.
- Postgres tests extend `AbstractPostgresContainerTest`.
- Docs and `CLAUDE.md` change in the same change as the code (Task 3).

## Validation Commands

Run from this repository root, **in the foreground**, never two Gradle builds at once. They must be green after every task.

```bash
export TESTCONTAINERS_RYUK_DISABLED=true JAVA_TOOL_OPTIONS=-XX:UseSVE=0
flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

Checkstyle is not part of the build here and ralphex has left findings before (line length over 120, single-line Javadoc, method names
matching `^[a-z][a-z0-9][a-zA-Z0-9_]*$`): the second command must print `checkstyle: OK`.

## Implementation Steps

### Task 1: The domain read
- [x] Tests first in `GazetteResendsTest.java` (or a new `GazetteResendRecipientTest.java` beside it): a Team leader and a Delivery Manager get the saved email and
  revision; a caseworker is refused before anything is read; an unknown batch is `NotFoundError`; a legacy batch that exists answers; no saved recipient answers
  a null email; after the settings change the revision moves (decision 7, both halves).
- [x] `domain/gazette/GazetteResendRecipient.java` (record) and `GazetteResendStatuses.recipient`.

### Task 2: The operation
- [x] Tests first in `CaseworkerGazetteControllerTest.java`: 200 for both Gazette roles with exactly the two fields; 403 for a caseworker and for the deprecated admin role;
  401 with no token; 404 for an unknown batch; the published schema's property set is exactly `recipientEmail` and `recipientRevision`, the email nullable.
- [x] `api/caseworker/dto/GazetteResendRecipientResponse.java`, the controller method with its `@Operation` text (requires ACCESS_GAZETTE; "the address a
  resend goes to and the revision to send back as `recipientRevision`"), and `OpenAPIPublisherTest`'s expected paths.
- [x] `StaffAccessRulesTest` and any other test that enumerates the operations or paths: let the build name them; update only the lists, never an assertion's meaning.

### Task 3: Documentation
- [x] `CLAUDE.md`: the layout line's operation count, and one sentence in the Gazette paragraph's resend passage: a Team leader reads the current recipient and
  revision from `GET …/resend-recipient`, because the settings read is Delivery Manager only. `README.md` and `docs/STAFF-ROLE-RELEASE.md` counts, per Context.
- [x] Move this plan to `docs/plans/completed/` as the last step, and record the final validation results in it.

## Success criteria

- A Team leader can read the saved recipient and its revision for a batch and a resend admitted with that revision succeeds; the settings read is unchanged;
  every validation command is green and checkstyle prints OK.

## Not in this plan

- The admin screen (its own plan, `docs/plans/20261203-gazette-resend.md` in deed-poll-admin, resumes once this merges and its spec is refreshed).

## Final validation (2026-12-04)

- `./gradlew build` (no-checkstyle init script): BUILD SUCCESSFUL.
- `checkstyle.sh .`: checkstyle: OK.
- `git diff --check`: clean.
