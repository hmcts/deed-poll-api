# Plan: citizens' draft applications in deed-poll-api (phase 2a of 4)

## Overview

deed-poll-web signs citizens in with IDAM (phase 1, deed-poll-web `docs/plans/20261201-citizen-sign-in.md`). This
plan gives the api what save and return needs: the citizen's own IDAM bearer on `/citizen/**`, draft applications
owned by the citizen's IDAM `uid`, kept for a Delivery Manager setting (30 days to start, Steve 2026-12-01) and then
deleted, and the first `/citizen/**` operations. Decided in ADR-0011 and ADR-0012 (deed-poll-documentation#15).

Phase 2 is three plans, one per repo, in this order:

1. **This plan (deed-poll-api).** Must be deployed before the other two use it.
2. deed-poll-admin `docs/plans/20261202-citizen-2b-draft-retention-setting.md`: the Delivery Manager's setting.
3. deed-poll-web `docs/plans/20261202-citizen-2c-save-and-return.md`: answers saved through the api.

**Submission is not in phase 2.** Turning a draft into a case needs a reference (prod creation is off until the online
route has its own serial range, api#181) and Fees & Pay (`docs/plans/fees-and-pay-1-ways-to-pay-card.md`).

## Context

`P/` is `src/main/java/uk/gov/hmcts/reform/deedpoll/`; `T/` is `src/test/java/uk/gov/hmcts/reform/deedpoll/`.

- **The citizen chain today**: `P/config/SecurityConfiguration.java`, `citizenFilterChain` (`@Order(2)`,
  `CITIZEN_PATH`, `CITIZEN_CALLERS = ["deed_poll_web"]`): S2S only, then `permitAll`. `T/config/CitizenSecurityTest.java`
  proves it with a stand-in controller. `P/api/citizen/controller/package-info.java` and `P/api/citizen/dto/package-info.java`
  reserve the namespace.
- **How a staff bearer is validated**: `P/auth/IdamJwtDecoder.java` (RS256, discovered JWKS, issuer, audiences from
  `idam.api.audiences`, `IdamAudienceValidator`, `IdamAccessTokenValidator`), then `P/auth/IdamAuthenticationConverter.java`
  and `P/auth/IdamUserInfoClient.java` (userinfo, checked against the token's `sub`, uncached).
- **Staff identity is userinfo `sub`** (`P/domain/auth/IdamClaims.java:56`), which in CFT IDAM can be the email
  address. A citizen is identified by userinfo `uid` instead (decision 2).
- **Process settings**: `P/domain/settings/ProcessSettings.java`, `ProcessSettingsService.java`,
  `P/repository/ProcessSettingsRepository.java`, `P/api/caseworker/controller/CaseworkerProcessSettingsController.java`.
  The precedent for a new field is `deletion_grace_days` in `src/main/resources/db/migration/V50__application_deletion_removed_documents.sql`.
- **A bounded worker**: `P/domain/deletion/DeletionCleanupTimer.java` (conditional bean, `@Scheduled`, `SKIP LOCKED`).
- **Staging**: `P/domain/staging/OwnedStaging.java`, `StageOwner.java` (`Kind.DRAFT`), `StagingPolicy.java`, and
  `P/domain/documents/UploadContentPolicy.java`.
- **Audit**: `P/domain/audit/AuditTrail.java`, `AuditAction.java`. **Security events**: `P/auth/SecurityEvents.java`.
  **Rate limits**: `P/config/RateLimitFilter.java`, `RateLimitBucket.java`, `docs/RATE-LIMITS.md`.
- **Application deletion**: `P/domain/deletion/DeletionFinalisation.java`.
- **Test support**: `T/auth/StubIdam.java`, `T/auth/StubS2s.java`, `T/config/AbstractPostgresContainerTest.java`,
  `T/config/NamespaceSeparationSecurityTest.java`.
- **The consumer's contract** is deed-poll-web `libs/deed-poll-api-client/openapi.yaml` ("the consumer's view,
  written first"), read from the sibling clone `../deed-poll-web` at `origin/master` (`git -C ../deed-poll-web show
  origin/master:libs/deed-poll-api-client/openapi.yaml`). This plan publishes the real one.
- Read `CLAUDE.md` before starting: its rules on Flyway, audit, rate limiting, staging and security are binding.

## Decisions (implement these, do not revisit)

1. **Both credentials on every `/citizen/**` request.** `citizenFilterChain` keeps its S2S check and adds the citizen's
   IDAM bearer, validated as the staff chain validates one. S2S alone, a bearer alone, or a bearer for another client
   is 401; another service is 403. No role is required.
   - **The citizen chain has its own audience list** (`IDAM_CITIZEN_AUDIENCES`, `idam.api.citizen-audiences`, set to
     `deed-poll-web`). `IDAM_API_AUDIENCES` is unchanged and does **not** gain `deed-poll-web`, so a self-registered
     citizen's token is refused by the staff chains before any userinfo call.
   - **The `uid` is cached per token** on the citizen chain only: keyed on a SHA-256 of the token, for at most 5
     minutes or the token's remaining life, whichever is shorter. Staff userinfo stays uncached. IDAM unreachable is a
     5xx, never a 401.
2. **The citizen is their userinfo `uid`.** A `CitizenCaller(uid)` record in `P/domain/citizen/`, never a
   `CurrentUser`, so no staff capability check can be satisfied by a citizen. A userinfo response without a non-blank
   `uid` is 401.
3. **Drafts have their own table**, `deedpoll_citizen_application`, never `deedpoll_deedpoll` (whose state is
   date-derived, has no draft and feeds caseworker lists, MI, CCD and the Gazette). Columns: `id` (uuid, generated
   UUIDv4), `owner_uid` (text, not null, indexed), `answers` (jsonb), `progress` (jsonb: pages visited), `citizenship`
   (jsonb, nullable), `revision` (integer), `save_count` (integer), `created_at`, `updated_at`, `expires_at`
   (timestamptz, not null, indexed), `deed_poll_id` (uuid, nullable, for submission later). Never projected to CCD.
   - **At most 10 drafts per `uid`**: an eleventh create is 409 `TOO_MANY_DRAFTS`.
   - **Application deletion clears `deed_poll_id`** in `DeletionFinalisation`, in its transaction.
4. **Every query is scoped to the owner** (`WHERE id = ? AND owner_uid = ?`, and `expires_at > now()`). Another
   citizen's id, an expired draft and an id that never existed all answer the same **404**.
5. **The operations**, in `P/api/citizen/controller/` with their own DTOs in `P/api/citizen/dto/`:
   - `POST /citizen/applications` `{answers, progress, citizenship?}`: create a draft with its first page. 201.
   - `GET /citizen/applications`: the caller's drafts, newest first, `{id, updated_at, expires_at}` each.
   - `GET /citizen/applications/{id}`: `{id, answers, progress, citizenship, revision, expires_at, created_at}`.
   - `PATCH /citizen/applications/{id}` `{revision, answers: {field: value | null}, progress, citizenship?}`: save
     one page; `null` removes a field. A stale `revision` is 409 `STALE_REVISION`.
   - `DELETE /citizen/applications/{id}`: 204.
   Validation is shape and size only: field names `^[a-z0-9_]{1,64}$`, values a string, a list of strings or a map of
   strings, at most 64 KiB of answers in total. The journey's own rules stay in web until submission.
6. **Retention.** `draft_retention_days` joins `deedpoll_process_settings`: `integer NOT NULL DEFAULT 30 CHECK
   (draft_retention_days BETWEEN 1 AND 90)`, under `MANAGE_PROCESS_CONFIG`, history in
   `deedpoll_process_settings_change`, **optional on the PUT** for one release so this deploys before admin.
   - `expires_at` is **stored at each save**: the save time plus the setting as it is then, never later than
     `created_at` plus **90 days**.
   - **A change to the setting applies to drafts saved afterwards only.**
   - The 90-day cap was confirmed by the service owner on 2026-12-03 and is recorded in ADR-0011
     (`deed-poll-documentation`, hmcts/deed-poll-documentation#15).
7. **Expiry is a security control.** Reads refuse an expired draft (decision 4). `CitizenDraftExpiry`, a bounded sweep
   modelled on `DeletionCleanupTimer`, deletes drafts whose `expires_at` has passed, `FOR UPDATE SKIP LOCKED`, in
   batches (`CITIZEN_DRAFT_EXPIRY_BATCH_SIZE`, default 100) on an interval (`CITIZEN_DRAFT_EXPIRY_INTERVAL`, `PT15M`).
   **On by default**; `CITIZEN_DRAFT_EXPIRY_ENABLED=false` switches it off. It logs counts only, and a WARN names the
   count when drafts more than 24 hours past `expires_at` remain.
8. **Uploads to a draft** (Task 4, **only if the staging budgets are agreed**, CLAUDE.md "Owned staging is a trusted
   domain seam"): `POST /citizen/applications/{id}/documents` (multipart, one file) stages it under `OwnedStaging` with
   `StageOwner.Kind.DRAFT` and the draft's id, `UploadContentPolicy.verify` first; `GET` lists, `DELETE
   .../documents/{documentId}` removes one. Per draft at most 10 files of 7 MB; a per-`uid` byte cap; drafts' own
   budget apart from `DOCUMENT_STAGING_MAX_TOTAL_BYTES`. A staged file's expiry follows the draft's `expires_at`.
   Deleting or expiring a draft deletes its files. The CLAUDE.md rule is rewritten in the same change.
9. **The contract.** These operations, under a `CitizenAuthorization` security scheme (S2S plus bearer), are the
   published spec for web. Submit, fee and payment operations are not added.
10. **Rate limits.** A citizen-chain instance of `RateLimitFilter`'s shape, after the chain's authorisation, keyed on
    the `uid`, reading nothing from the body first, honouring `RATE_LIMIT_MODE`, with an upload budget apart.
    `securityFilterChain`'s own filter is untouched.
11. **Audit**: `CITIZEN_DRAFT_CREATED` and `CITIZEN_DRAFT_DELETED` with a citizen actor (the `uid`, no name), and
    `CITIZEN_DRAFT_EXPIRED` with the system actor. Field names only, never values. Page saves are not audited; the
    draft's `save_count` counts them.
12. **Security events** on the citizen chain put a SHA-256 prefix of the `uid` in the MDC, never the `uid`.

## Development Approach

- One task at a time, in order. Commit after each task with a message naming it.
- Tests first where the behaviour is a rule (ownership, expiry, retention, audiences).
- **Never edit a V-file once its preview has deployed** (previews migrate AAT's database). Take the next free number
  when the migration is written (V56 is the latest at `082629e3`; another may land first), and never reserve one.
- Never log a `uid`, a token, an answer, a file name, an email address or a name.
- No citizen DTO may depend on a caseworker one (`NamespaceSeparationSecurityTest`).

## Validation Commands

Run from this repository root, **in the foreground**, never two Gradle builds at once. They must be green after every
task. Baseline: master `082629e3`.

```bash
export TESTCONTAINERS_RYUK_DISABLED=true JAVA_TOOL_OPTIONS=-XX:UseSVE=0
flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

## Implementation Steps

### Task 1: The citizen chain authenticates the citizen
- [x] `IDAM_CITIZEN_AUDIENCES` in `src/main/resources/application.yaml` and the chart's `values.yaml`
  (`deed-poll-web`), and a citizen `JwtDecoder` built as `IdamJwtDecoder` builds the staff one but with that list.
- [x] `citizenFilterChain` in `P/config/SecurityConfiguration.java`: S2S as now, then a resource server with the citizen
  decoder and a converter that reads userinfo through `P/auth/IdamUserInfoClient.java`, takes `uid`, caches it
  (decision 1) and yields `CitizenCaller` (decision 2). Security events as decision 12.
- [x] Extend `T/config/CitizenSecurityTest.java`: both credentials pass; S2S alone, bearer alone, a deed-poll-admin
  bearer, an expired or wrongly signed bearer, and userinfo without `uid` are 401; another service is 403; IDAM
  unreachable is 5xx; a second request with the same token makes no second userinfo call. New test that a
  `deed-poll-web` bearer on `/caseworker/cases` and `/me` is 401 with no userinfo call (`StubIdam` counts calls).

### Task 2: Drafts and their operations
- [x] The migration (decision 3), an entity or JdbcTemplate repository in `P/repository/`, and a service in
  `P/domain/citizen/` scoped by owner (decision 4).
- [x] The five operations (decision 5) in `P/api/citizen/controller/CitizenApplicationController.java` with DTOs in
  `P/api/citizen/dto/`; replace the package-info "deliberately empty" text.
- [x] Tests against Postgres (`AbstractPostgresContainerTest`): create, read, save with a null removing a field,
  stale revision 409, delete, the eleventh draft 409, the size cap, and the same 404 for another citizen's id, an
  expired draft and an unknown id. `NamespaceSeparationSecurityTest` stays green.

### Task 3: Retention and expiry
- [x] `draft_retention_days` (decision 6) through `ProcessSettings`, `ProcessSettingsService` (a `draftRetention()`
  accessor), `ProcessSettingsRepository` and `CaseworkerProcessSettingsController`'s DTOs, optional on the PUT.
- [x] `expires_at` set at each save from the setting then, capped at `created_at` + 90 days. Tests: a later change to
  the setting does not move an existing draft's `expires_at`; the cap holds after many saves.
- [x] `CitizenDraftExpiry` (decision 7) in `P/domain/citizen/`. Tests: it deletes only expired drafts, two concurrent
  runs never delete one row twice, it is on by default and off when switched off.
- [x] `DeletionFinalisation` clears `deed_poll_id` (decision 3), with a test.

### Task 4: Draft documents (only with agreed staging budgets)
- [x] (skipped - no agreed citizen staging budget is recorded: CLAUDE.md and 03b say production quotas need release agreement) Before starting, check `docs/plans/` and `CLAUDE.md` for an agreed citizen staging budget. **If none is
  recorded, do not implement this task**: mark it skipped with that reason, and go on to Task 5.
- [x] (skipped - see above) Otherwise decision 8, reusing `OwnedStaging` and `StagingPolicy`, with tests for the caps, the budget, a file
  following its draft's expiry, and deletion with the draft.

### Task 5: Rate limits, audit and the published contract
- [x] The citizen rate limiter (decision 10) with tests; `docs/RATE-LIMITS.md` updated.
- [x] The three `AuditAction`s (decision 11) recorded through `AuditTrail`, with tests that no answer value is written.
- [x] The OpenAPI document publishes the citizen operations under `CitizenAuthorization`; the OpenAPI tests updated.
- [x] `CLAUDE.md` ("`/citizen/**` has its own chain, and wants a service, not a user", the layout table) and
  `docs/` updated for the citizen surface.

## Success criteria

- Every validation command green; the citizen operations published; a staff-chain refusal of a citizen token proven
  to make no userinfo call; expiry and retention proven against Postgres.
- Admin (2b) and web (2c) can be built against the published contract.
