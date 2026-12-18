# deed-poll-api

Repo-level guidance. The workspace-level file at `../CLAUDE.md` covers navigating the CFT workspace;
this one covers the conventions of *this* clone, which are mostly non-obvious and several of which
break silently if ignored.

## What this service is

The Spring Boot 3 backend for deed poll case management, on Java 21 with Gradle. It is a **port** of
the TypeScript domain layer in the sibling repo `hmcts/deed-poll-admin` (`libs/deed-poll`), which is
the specification. It replaces that repo's `apps/api`.

Plan 02 built a **minimal decentralised CCD foundation** (2026-09-27): one CCD case per deed-poll record, linked
by the record's UUID, created through data-store's public API by one linking operation. Plan 02b (2026-09-27)
calls it from a sweep on the case list request, **switched off by default**, and gives admins two repair moves out of
`NeedsRepair` under `/caseworker/ccd-attempts`. Plan 20261201 (2026-12-01) also links a new case straight after its
create and on a timer on every pod, under the same switch, with a capped back-off. The relational record stays authoritative; CCD holds a projection of
it. It is proven against WireMock and a local cftlib stack on placeholder identifiers only — **nothing is
onboarded**, and `docs/CCD-SMOKE.md` is the AAT procedure that waits on it. Plan 03a adds CDAM uploads behind
`deedpoll.documents.store` (the filesystem stays the default), attached to the case by its document event.
Plan 03b adds durable deed preparation, service-authorised correspondence reads, per-row notification claims,
and owned staging with bounded scheduled expiry. Plan 20261214-citizen-5a adds the citizen adapter: draft uploads,
queued at submit and attached by a job once the case is linked (`docs/CITIZEN-DOCUMENTS.md`), behind staging, which
the chart keeps off. Existing Local rows still require 03c. Local proof is not onboarding or rollout approval. See
`docs/RESUME.md` and `docs/plans/`.

## Layout

```
api/caseworker/{controller,dto}   the caseworker HTTP surface — 35 operations across 22 paths, plus the REPAIR_CCD-protected
                                  /caseworker/ccd-attempts (3 operations, counted apart as CCD_ATTEMPT_PATHS)
                                  and POST /caseworker/citizen-evidence/{id}/retry (REPAIR_CCD; counted apart)
                                  and /caseworker/gazette-notices (1 history GET, counted apart)
                                  and /caseworker/gazette-settings (ACCESS_GAZETTE and MANAGE_PROCESS_CONFIG GET/PUT: Delivery Manager only)
                                  and /caseworker/process-settings (MANAGE_PROCESS_CONFIG GET/PUT, counted apart)
                                  and /caseworker/process-settings/bank-holidays (any staff GET; POST and
                                  DELETE …/{date} need MANAGE_PROCESS_CONFIG; counted apart)
                                  and /caseworker/masters (any staff GET; POST and PATCH …/{id} need
                                  MANAGE_PROCESS_CONFIG; counted apart)
                                  and /caseworker/referral-queue (ALLOCATE_REFERRALS GET, and POST …/sends;
                                  counted apart)
                                  and /caseworker/management-information (4 aggregate GETs,
                                  VIEW_MANAGEMENT_INFORMATION; counted apart as MI_PATHS)
                                  plus 9 Gazette preview/request/status/member/resend operations (resend: POST and GET list/one under /caseworker/gazette-notices/{batchId}/resends, and GET …/resend-recipient) (ACCESS_GAZETTE: Team leader or Delivery Manager)
                                  plus GET …/documents/{documentId}/preview (counted apart as PREVIEW_PATHS)
                                  plus /caseworker/guidance (2 reader GETs for any staff role, 8 EDIT_GUIDANCE routes;
                                  counted apart as GUIDANCE_PATHS with /judicial/guidance)
                                  plus POST /caseworker/cases/{id}/deletion-requests, GET
                                  /caseworker/application-deletions/{requestId} and POST …/{requestId}/restore
                                  (DELETE_APPLICATION, Delivery Manager only; counted apart as DELETION_PATHS)
                                  plus POST /caseworker/cases/{id}/documents/{documentId}/deletion-requests and GET
                                  /caseworker/cases/{id}/document-deletions/{requestId} (any staff role, no judicial
                                  route; counted apart as DOCUMENT_DELETION_PATHS)
api/judicial/{controller,dto}     the judicial surface — 8 operations, keyed on the referral, never on the case,
                                  plus its own document preview (counted apart with the caseworker one)
api/citizen/{controller,dto}      the citizen's draft applications (11 operations under /citizen/applications: five draft ones, submit,
                                  POST/GET …/{id}/payment, and POST/GET …/{id}/documents and DELETE …/{documentId}), for
                                  deed-poll-web only, behind citizenFilterChain (S2S plus the citizen's own bearer)
domain/citizen                    CitizenCaller (the uid), the draft service and schemas, CitizenDraftExpiry, CitizenSubmitService, CitizenApplicationMapper, CitizenApplicationCheck (the mapping and completeness check submit and payment start share), the PaymentGate seam (PaymentGateChoice, GovUkPayPaymentGate), CitizenPaymentService, CitizenConfirmation*, CitizenDocumentService (draft uploads), CitizenEvidenceAttachment (the job) and CitizenEvidenceRepairs (the staff retry) — NOT a port
govukpay/                         the GOV.UK Pay public API client (create and get a payment): key, URL, return URL and bounded
                                  timeouts in GovUkPayProperties — NOT a port
api/caller/{controller,dto}       GET /me, the caller's own areas and capabilities — outside both staff areas,
                                  because a caller with no deed-poll role must be told so rather than refused
domain/{deedpoll,notes,witnesses,documents}   the ported specification layer
domain/savedqueries               saved and shared case-list queries — NOT a port, no reference to compare
domain/referrals                  referrals to the judiciary and the applicant's confirmation — NOT a port
domain/settings                   the Delivery Manager's process settings (V40, extended by V42 and later): the
                                  processing window, reminder interval, window cap and two referral windows, the
                                  citizen fee (V64), plus the England and Wales bank holidays
                                  (BankHolidays.isWorkingDay) — NOT a port
domain/masters                    the Masters list (V42) a Delivery Manager keeps, linked to IDAM by email on a
                                  judge's first judicial request (config/MasterLinking), and the Masters' sent and
                                  reminder emails with their ledger (V44) — NOT a port
domain/deletion                   the Delivery Manager's permanent application deletion: admission, the fence
                                  (DeletionFence), restore in the grace period (DeletionRestoreRule), the cleanup
                                  worker (DeletionCleanup, off by default) and DeletionFinalisation — NOT a port
domain/mi                         the management information figures (K1 to K4) from the case's dates, read
                                  by repository/ManagementInformationRepository's constant SQL, and StageTimings, the
                                  citizen dashboard's internal 90-day medians — NOT a port
domain/guidance                   the staff guidance (V70): published readers, the editors' draft, publish, versions and
                                  restore, and GuideContentRules (docs/GUIDANCE.md) — NOT a port
domain/deeds                      fills the court's two Word deed templates from a case — NOT a port
domain/documents/deletion         staff permanent document deletion: admission, the in-request remote steps, the
                                  recovery sweep and completion (DocumentDeletions, docs/DOCUMENT-DELETION.md) — NOT a port
domain/documents/preview          transient PDF renditions for the admin viewer, DOCX via Docmosis — NOT a port;
                                  domain/documents must not depend on it (PreviewBoundaryTest)
domain/auth                       CurrentUser, IdamClaims, Role — transport-independent
domain/audit                      the append-only audit trail (V36): AuditTrail, its AuditAction vocabulary, ReadAudit
                                  — NOT a port
notify/                           the GOV.UK Notify outbox: compose, enqueue, drain — NOT a port
notify/DocumentUploads            turns the document ids frozen on an outbox row into Notify uploads at drain
                                  time — a time-limited download link, never an attachment; the row is read and
                                  never rewritten, because a token expires and would be at rest in the database
auth/                             IDAM resource-server wiring (transport), plus the RAS client behind deedpoll.roles.am
entity/, repository/              JPA over a Flyway-owned schema
ccd/                             the decentralised CCD case type, its persistence handler and view, the one
                                  linking operation with its attempt ledger, the sweep that calls it (from the case
                                  list and every pod's CcdLinkingTimer), the link after a create (CcdLinkOnCreate),
                                  the admin repairs (CcdAttemptRepairs), and the Retain and Dispose policy with its
                                  disposal events (DeedPollRetainAndDisposePolicy, DisposalEventsHandler) — NOT a port
health/                          readiness that names the missing tables
storage/                         filesystem/CDAM stores, remote progress, onboarding guard and state metrics
src/main/resources/deed-templates/  VENDORED Word templates: LOC020 and LOC022, plus their provenance
src/test/resources/reference/    VENDORED specification: TypeScript source and Dataverse exports
src/test/resources/ccd-definition/  the generated CCD definition, pinned — DeedPollDefinitionTest compares every file
src/cftlib/, src/cftlibTest/     the in-process CCD/CDAM stack and linking/document journeys; local only
```

## Staff permissions

`caseworker-deedpoll-team-leader` grants OVERRIDE_PRIVACY, DELETE_NOTE, DELETE_WITNESS,
MANAGE_SHARED_QUERIES, REPAIR_CCD and ALLOCATE_REFERRALS (the referral queue, sending to Masters and reassigning;
plan F1), VIEW_MANAGEMENT_INFORMATION (the aggregate MI figures; plan 20261103-mi-dashboard) and ACCESS_GAZETTE (reviewing
and sending Gazette batches, and their history; the business, 2026-11-25) and EDIT_GUIDANCE (editing and publishing the
staff guidance; Steve, 2026-12-18).
`caseworker-deedpoll-delivery-manager` inherits all nine and alone grants MANAGE_PROCESS_CONFIG (the process settings, the
bank holidays, the Masters list's writes and the Gazette recipient; any staff role reads the Masters list and the bank
holidays) and DELETE_APPLICATION (permanent application deletion, `docs/APPLICATION-DELETION.md`; there is no other way
to delete a case; it also restores an application during its deletion's grace period). The Gazette recipient's GET and
PUT need both ACCESS_GAZETTE and MANAGE_PROCESS_CONFIG, so a Team leader sends batches to a recipient only a Delivery
Manager sets. The deprecated
`caseworker-deedpoll-admin` temporarily grants only the Team leader's first six: never VIEW_MANAGEMENT_INFORMATION or ACCESS_GAZETTE. Resolve capabilities from verified roles; the retained privacy boolean is derived.
Every Gazette operation and the named `readyForPublication` worklist/count (including saved-query
links) requires ACCESS_GAZETTE, with 403 before reads or side effects. Ordinary field conditions
and case visibility remain unchanged. Neither new role grants judicial or system authority.
Saved-query private visibility and ownership still use the subject. Background Gazette completion
uses durable admitted authority; never rewrite historical attribution. See the
[permission plan](docs/plans/completed/20261009-team-leader-delivery-manager.md) for migration and rollout.

### `GET /me`, the one route outside a staff area

`SecurityConfiguration.ANY_AUTHENTICATED_PATHS` is exactly `{"/me"}`, matched `.authenticated()` ahead of
`anyRequest()`, and `StaffAccessRulesTest` asserts both that set and that every other route sits in a `StaffArea`.
Adding a path there is a reviewed change, not a way round the H1 check. `/me` is not public: no token is 401.
- **The flags are the chain's own rule.** `staff` and `judicial` are `StaffArea.admits` over the authenticated
  authorities, the same authorities the `/caseworker/**` and `/judicial/**` rules check, so `staff: false` means a 403
  on `/caseworker/**`.
- **The caseworker rule has no mode.** It is `hasAnyAuthority(StaffArea.CASEWORKER.authorities())`, as the judicial
  rule is. OWASP plan 01 Task 12 (2026-11-17) removed report mode, `StaffGate` and `STAFF_GATE_MODE`;
  `CaseworkerStaffRuleIgnoresReportTest` pins that a leftover setting opens nothing, and no chart values file may set it
  (`DeploymentChartConformanceTest`). Rollback is a revert.
- **No identity.** No subject, name, raw role names, AM assignments or role source, and `Cache-Control: no-store`.
  Admin has identity from IDAM; a second route publishing the subject is the leak the Gazette review found.
- Capabilities are `RoleCapabilities.forRoles` in `Capability` declaration order, so a new `Capability` reaches
  admin with no change here, and `CallerAccessOpenApiTest` holds the published enum to `Capability.values()`.

### AM as a second role source (off by default)

`deedpoll.roles.am.enabled` (`ROLE_ASSIGNMENT_ENABLED`, default false) makes `IdamAuthenticationConverter`
union the caller's AM organisational role assignments into the IDAM-derived roles. It adds no new `Role` or
`Capability`, and subject and name still come from IDAM. The mapping is pure, in `domain/auth/AmRoles`:

| RAS assignment | Role |
|---|---|
| `ctsc` | `CASEWORKER` |
| `ctsc-team-leader` | `TEAM_LEADER` |
| `ctsc-team-leader` whose `authorisations` holds `ROLE_ASSIGNMENT_GAZETTE_SKILL` | also `DELIVERY_MANAGER` |
| `judge`, `fee-paid-judge` | `JUDICIAL` |

Every other name maps to nothing. An assignment counts only if it is `ORGANISATION`, not `SPECIFIC`, inside
its begin/end window, and its `attributes.jurisdiction` equals `ROLE_ASSIGNMENT_JURISDICTION` (default
`DEEDPOLL`). **Never drop the jurisdiction filter**: `ctsc` and `ctsc-team-leader` are shared across services,
and without it a Probate team leader becomes a deed poll Team leader. With the skill empty (the default), AM
never yields a Delivery Manager.

- **No cache**, for `IdamUserInfoClient`'s reason: a cached role outlives its removal. One RAS call per
  authenticated request (`GET /am/role-assignments/actors/{subject}`, the caller's own token plus S2S).
- **Failure adds nothing.** `AmRoleSource` turns RAS unreachable, non-2xx or an unreadable body into a WARN and
  no AM roles. The WARN gives a 12-hex-digit hash of the subject and the status, never the token, the body or
  the cause (its message carries the URL, which carries the subject). A 404 means no assignments, with no WARN.
- **The CCD system user never calls RAS**, and `/ccd-persistence/**` (`CcdCallerAuthenticationConverter`) stays
  IDAM-only. CCD document access for AM-only users needs a later definition change.

Activation, none of it done in this repo:
- RAS adds `deed_poll_api` to `ROLE_ASSIGNMENT_S2S_AUTHORISED_SERVICES`.
- RD allocates the service code, and CRD/JRD profiles exist.
- Then one flux PR to `apps/deed-poll/deed-poll-api/aat.yaml` sets `ROLE_ASSIGNMENT_URL`,
  `ROLE_ASSIGNMENT_GAZETTE_SKILL` and `ROLE_ASSIGNMENT_ENABLED=true`.

**The chart mounts the outbound S2S secret, and every deployed environment has it.** deed-poll-infra copies
`microservicekey-deed-poll-api` from `s2s-{env}` into `deed-poll-{env}` as `api-s2s-secret` in aat, demo, ithc and prod
(`api-identity.tf`). The chart's `values.yaml` mounts it as `DEED_POLL_API_S2S_SECRET`, alongside the IDAM client and
system-user secrets, and derives the CCD/CDAM/S2S URLs from `global.environment`. cnp-flux-config overrides only
what genuinely differs (the ForgeRock issuer, prod's hosts and prod's secret list). **A new environment needs that
infra gate first**, or its deploy fails on a missing secret. The same secret serves data-store, CDAM and RAS. See
`docs/plans/20261014-am-role-source.md`.

### Additional IDAM issuers (empty by default)

`IDAM_API_ADDITIONAL_ISSUERS` (`idam.api.additional-issuers`) lists further `iss` values the one `JwtDecoder` accepts,
and so both chains accept them. It exists because AAT's password-grant tokens carry ForgeRock's internal issuer
(`https://forgerock-am.service.core-compute-idam-aat2.internal:8443/openam/oauth2/realms/root/realms/hmcts`),
not the discovered `hmcts-access` one. Linking signs in as the system user with such a token, and data-store
forwards it to `/ccd-persistence`, so without the setting every CCD link is a 401. **It is a name, not a trust
root.** Keys still come only from discovery of `IDAM_API_ISSUER_URL`, nothing is fetched for an additional issuer,
and a token signed by any other key fails before its issuer is read. A configured entry is trimmed and loses one trailing
`/`, and is converted as Spring converts a token's `iss` (`URI.toURL().toExternalForm()`, which lower-cases the
scheme only), so the two sides compare alike. The comparison is then exact inside Spring's own `JwtClaimValidator`:
no prefix, host case, path or slash leniency. Configure the issuer exactly as tokens carry it. Each entry must be an absolute `https` URL or start-up fails. The chart's `values.yaml` leaves it unset, because the ForgeRock host differs per environment (`idam-aat2`,
`idam-ithc`, `idam-prod2`); each environment's flux sets its own. See
`docs/plans/20261016-additional-idam-issuers.md`.

### `/citizen/**` has its own chain, and wants a service and a citizen

`SecurityConfiguration.citizenFilterChain` (`@Order(2)`) admits a request only once `ServiceAuthFilter` has verified
an S2S token for a service in `CITIZEN_CALLERS`, which is exactly `["deed_poll_web"]` (pinned by
`StaffAccessRulesTest`, so widening it is a reviewed change), **and** the citizen's own IDAM bearer: S2S alone, a bearer
alone or a bearer for another client is 401; another service is 403. No role is needed.
- **Its own audiences.** `IDAM_CITIZEN_AUDIENCES` (`idam.api.citizen-audiences`, `deed-poll-web`) is the citizen
  decoder's list. `IDAM_API_AUDIENCES` never gains `deed-poll-web`, so a citizen's token is refused by the staff chains
  before any userinfo call.
- **The citizen is their userinfo `uid`, never a `CurrentUser`.** `CitizenCaller(uid)` (`domain/citizen`),
  read by `CitizenCallers.required()`; no staff capability check can be satisfied by one. The `uid` is cached per token
  (SHA-256 key, five minutes at most); staff userinfo stays uncached. **A `uid` is never logged, put in the MDC or a
  rate-limit row**: `logId()` (12 hex digits) for logs, `digest()` for the counter.
- **Drafts** are `deedpoll_citizen_application` (V57), never `deedpoll_deedpoll`. Every query is scoped to
  `owner_uid` and `expires_at > now()`; another citizen's id, an expired draft and an unknown id are the same 404.
  `expires_at` is stored at each save (the `draft_retention_days` setting then, capped at 90 days from creation);
  `CitizenDraftExpiry` deletes the expired, on by default (`CITIZEN_DRAFT_EXPIRY_ENABLED`). Application deletion
  clears `deed_poll_id`. **At most 3 open drafts per citizen**: a fourth create is 409 `TOO_MANY_DRAFTS`, counted under
  a lock on the caller; submitted applications do not count.
- **A draft holds the citizen's evidence as owned stages** (plan 20261214-citizen-5a; `docs/CITIZEN-DOCUMENTS.md`).
  `POST`/`GET /citizen/applications/{id}/documents` and `DELETE …/{documentId}`, on the caller's own live draft only,
  503 `DOCUMENT_UPLOAD_UNAVAILABLE` while `DOCUMENT_STAGING_ENABLED` is false (the chart's value everywhere). `field` is
  one of exactly four names (the minor's consent letter is the third, V67; evidence for a request to the court the
  fourth, V69, never required), and `EvidenceField` is the one field-to-type mapping. Content is checked before anything is
  stored (the five staff types, 7 MB), the limits (10 per field, 20 and 140 MB per draft, 210 MB per citizen, 2 GiB
  for all citizens, outside `DOCUMENT_STAGING_MAX_TOTAL_BYTES` so a deed can always be prepared) are checked under the
  quota lock, and a file expires with its draft's 90-day cap and is discarded with the draft. The `Idempotency-Key`
  is the stage's operation id. Never publish a checksum, operation id, expiry, subject, stage state or case id, and
  never log or audit a file name. Payment start and submit refuse an application missing its required evidence
  (`CitizenApplicationCheck`); submit moves the files to `Queued` with one `deedpoll_citizen_evidence` row each (V66)
  in the case's own transaction. **`CitizenEvidenceAttachment`** attaches them on every pod's timer once the case is
  linked, deciding each outcome from the document row, never the exception; it stops a run at the first temporary
  outcome, never sends a file a third time, and a `NeedsAttention` row is one WARN (`Citizen evidence <id> needs
  attention: <OUTCOME>`, the line to alert on) and one case note per case, committed with the rows' `noted_at` and
  written by any later run if it was missed. **The staff retry**
  (`POST /caseworker/citizen-evidence/{id}/retry`, `REPAIR_CCD`) reopens only a row whose document is `Uploaded`/
  `AttachUncertain`, `UploadPending` with no upload counted, `Attached` with its read-back's tries used up (`ATTEMPTS_EXHAUSTED`, stage `Promoting`), or whose stage is still `Queued`; anything else is 409 `NEEDS_INVESTIGATION`. Application deletion
  refuses an unattached file (`CITIZEN_EVIDENCE_UNRESOLVED`). Demo cannot enable staging (no CDAM), and ADR-0008's
  retention sign-off is still open.
- **The list is the dashboard, and its default never changes** (plan 20261214; `docs/CITIZEN-DASHBOARD.md`). Without
  `include`, `GET /citizen/applications` answers exactly the unsubmitted, unexpired drafts it always did (today's web
  resume opens the newest); `?include=submitted` adds the caller's V62 submissions joined to the **live, unfenced** case
  (`DeletionFenceSql`), at most 100, so a case being deleted or deleted is absent. Any other `include` is 400. Each item is
  built field by field (`ApplicationSummaryResponse.from`): no case id, CCD reference, note, referral, Master, document,
  Gazette, fee or payment data. `status` is `CitizenApplicationStatus`, mapped only in `CitizenStatuses.of` from the
  stored `state` and `awaitingConfirmationSince` by an exhaustive `switch` with no `default`; never put a caseworker state
  on the wire, and never rename a member (web branches on them). `deletable` and `paid` are stored-status hints only.
  `next_step` (plan 20261214-citizen-4a) is null or `{usual_days, longer_than_usual}`, only for `RECEIVED` in state
  `Received` and for `BEING_ENROLLED` (`CitizenNextSteps`, the one statement of that rule), and never a count or a date.
- **A citizen's delete never removes a draft that holds money.** `CitizenDraftService.delete` refuses a caller
  transaction, abandons stale claims, refreshes an unfinished payment from GOV.UK Pay once (recorded only when
  `answeredBy` matches), then locks the draft and deletes `AND NOT HOLDS_MONEY`, re-asked after the lock because a
  payment claim holds the draft `FOR SHARE`. Still holding money is 409 `HOLDS_PAYMENT`, nothing audited; a failed read
  or no key refuses too, never a 503 and never a delete. `docs/CITIZEN-PAYMENT.md`.
- **Rate limits** are `CitizenRateLimitFilter` after the chain's authorisation, the `citizen-draft-read`,
  `citizen-draft-write` and `citizen-document-write` (60 per 10 minutes; upload and remove) buckets
  (`RateLimitBucket.citizen()`), keyed on the `uid`'s SHA-256 and honouring `RATE_LIMIT_MODE`. A citizen upload also
  takes the pod's in-flight permit shared with the staff upload (`UploadsInFlight`, 429 `Retry-After: 5`, every mode). `RateLimitFilter` stays on `securityFilterChain` only and never matches a citizen route.
- **Audit**: `CITIZEN_DRAFT_CREATED` (field names of the first page) and `CITIZEN_DRAFT_DELETED` under
  `AuditActor.citizen(uid)` (the `uid`, the fixed name "Citizen"), `CITIZEN_DRAFT_EXPIRED` under the system actor. No
  answer value is ever written; a page save is not audited (`save_count` counts them). `CITIZEN_DOCUMENT_UPLOADED` and
  `_REMOVED`, under the citizen, record the upload field's name only, never the file's name, size, type or checksum;
  `CITIZEN_EVIDENCE_QUEUED`, under the citizen on the draft and owned by the case, records `fileCount` only;
  `CITIZEN_EVIDENCE_RETRIED`, under the member of staff on the queue row, records `fromState`, `toState` and
  `outcome`. `CITIZEN_PAYMENT_STARTED`, under
  the citizen, records the field name and allowlisted detail `amountPence` only: never the payment id, reference or
  `nextUrl`.
- **Published** under `CitizenAuthorization` (the citizen's bearer) and `ServiceAuthorization` together, by
  `OpenAPICitizenSecurity`. See `docs/plans/completed/20261019-citizen-s2s-gate.md` and
  `docs/plans/20261202-citizen-2a-api-drafts.md`.

### Citizen submit turns a paid draft into a case (plan 20261207; `docs/CITIZEN-SUBMIT.md`)

`POST /citizen/applications/{id}/submit` checks in a fixed order: owner-scoped draft lock, replay (200 with the existing
reference, no payment re-check), creation switch (503 before anything is allocated), mapping, correspondence email and
completeness (400, field names only), `PaymentGate`, then one transaction (case, V62 `deedpoll_citizen_submission`, draft
marked submitted, V63 confirmation row). `CcdLinkOnCreate` and the confirmation drain run after commit, outside any
transaction, and never change the answer.
- **`PaymentGate` is the only evidence of payment**; a request never carries one. `PaymentGateChoice` picks one gate,
  failing closed: the stand-in only when `CITIZEN_PAYMENT_STAND_IN` is exactly true (tests and local; the chart sets it
  `false` everywhere, `DeploymentChartConformanceTest`), else `GovUkPayPaymentGate` when
  `GOVUK_PAY_API_KEY` is not blank, else `NotOnboardedPaymentGate`, which refuses everything.
- **The draft-to-case link is the submission row, not the draft**, so draft expiry cannot lose it; it goes with the case.
- **The case's `feeReference` is the GOV.UK Pay payment ID** (`VerifiedPayment.paymentId`; the stand-in's recorded
  reference), set on the patch in `persist` after the gate and before `createDeedPoll`, so one create and one audit event.
  It is not the merchant reference, which stays the replay key in the submission row. **On an online case (a submission
  row names it) staff cannot change it** (ADR-0015 in deed-poll-documentation): `DeedPollService.update` refuses a
  different value or a null with a 400 on `feeReference`, the same value is no change, and the case detail's required
  `readOnlyFields` (`OnlineCaseFields`, the one statement of the rule) says so. Earlier online cases keep an empty one;
  no backfill. Admin's copied spec needs a refresh for `readOnlyFields`, and this api deploys before admin's read-only
  Fee reference; admin must send the stored value or a null over an empty one, or omit the key.
- **The confirmation is not an `EmailTemplate`** and is not in `deedpoll_notification`: it has its own ledger
  (`deedpoll_citizen_confirmation`), is skipped while its template is unprovisioned, and writes no case note.
- The journey-to-column table is `docs/CITIZEN-ANSWER-MAPPING.md`, pinned to the vendored journey field list.
- **Three adult `/ajyourself` branches are accepted** (plan 20261213, Steve 2026-12-13): own name, a legal
  representative, and on behalf of an adult who cannot complete the form. The two latter require the
  `legalrepresentative_*` answers, written to the existing `representative*` columns (no migration, no branch column);
  own name refuses them. The submitter's email is still `applicantEmail` and gets the confirmation.
- **A parent's application for a minor is accepted** (plan 20261214-citizen-minor-journey, Steve 2026-12-14): always
  `Minor`, never `MinorTransgender`. The person with parental responsibility is the contact, on the applicant columns
  and also the representative's (the minor Gazette sheet publishes the representative); `parents` holds names only,
  because LOC022 prints it, and the relationships and second parent go to `parentRelationship`,
  `secondParentRelationship` and `secondParentName` (writable, not readable, not yet shown to staff). The age comes
  from `minorsdateofbirthandstatus_date_1` alone, as at the day received (`CitizenApplicationMapper.minorAge`); a
  married minor, 18 or over on that day, or a future date is refused, and 16 or 17 requires
  `minorsconsentletter_multiupload_1` (`CitizenApplicationCheck.requiredEvidence`, read from the patch's `ageOfMinor`).
  Each route refuses the other's answers by name, and a minor's column refusal names the minor's journey field
  (`journeyField(column, type)`).
- **The court-consideration answers are a flag, not a decision** (plan 20261217-citizen-court-consideration, Steve
  2026-12-17; `docs/CITIZEN-SUBMIT.md`). `courtconsideration_checkboxes_1` takes codes only (the five `ReferralReason`
  names `NonPublication`, `DomesticAbuse`, `SeparatedOrEstranged`, `DeclarantRequirementsNotMet`, `Other`, and an
  exclusive `None`), checked in `CitizenApplicationCheck` with `courtconsideration_textarea_1` (required beside a
  reason, 1 to 1,000 characters, line breaks once). Submit alone writes V69's `citizenConsiderations` (NULL never asked,
  `{}` for `None`, else the reasons in that order) and `citizenConsiderationDetails`; they are readable on the case
  detail only, never on the judicial view, and **no staff write may name them** (`OnlineCaseFields.named`, a 400 on
  any case, both always in `readOnlyFields`). Nothing is set from them: no referral, no Gazette field, no urgency, no
  CCD projection. An absent answer still submits with NULLs until web has shipped; requiring it then is a separate
  follow-up.

### Citizen payment is GOV.UK Pay direct, polled (plan 20261208; `docs/CITIZEN-PAYMENT.md`)

No CFT Fees & Pay and no webhook. `POST /citizen/applications/{id}/payment` starts a payment and
`GET …/payment` reads one; the api holds the key, and web holds none.
- **The fee is the Delivery Manager's `feeAmountPence`** (V64, 1–100,000 pence, NULL until set: start is a 503 and nothing
  reaches GOV.UK Pay). **It is frozen onto each payment** (V65's `amount_pence`) and the gate compares GOV.UK Pay's
  amount with that, never with the current setting.
- **Start refuses a draft submit would refuse** (`CitizenApplicationCheck`, shared with submit): submit's 400, only on
  the path that would create a payment, before any claim or GOV.UK Pay call. An in-progress or paid draft is answered
  as before, whatever its answers, so its return route still reaches submit.
- **The gate asks GOV.UK Pay at submit**: the stored id and the stored reference, `success`, the frozen amount. The stored
  `status` is a convenience and is never evidence. A 404 from GOV.UK Pay is 503, not "unpaid" (the key changed). At most one
  read retry, only on no answer or a 5xx.
- **A create is sent at most once and never retried.** A `creating` claim is committed first, and V65's partial unique
  index allows one per draft. Start is idempotent per draft: not finished answers the same `nextUrl`, `success` answers
  paid, and only `failed`/`cancelled`/`error` is replaced. An unknown status is never replaced.
- **Nothing from a request reaches GOV.UK Pay**: the reference is random (`DP-` + 20 hex digits), the description is
  fixed, the return URL is `CITIZEN_PAYMENT_RETURN_URL` + `/{draftId}`.
- **Money taken never loses its draft.** `CitizenApplicationRepository.HOLDS_MONEY` keeps an unsubmitted draft from
  expiry, or the citizen's own delete, unless its payment is known to have ended unpaid, and `ExpiredDraftPayments`
  refreshes up to 25 a run. V65 has
  **no foreign key** to the draft, so a deleted draft leaves its payment rows; never add a cascade.
- **Never log, audit or put in an error** the key, `nextUrl`, a response body, the `uid` or an email; a payment id only as
  its last four (`GovUkPayment.lastFour`). The one exception is the case's own `feeReference`: once the payment id is
  the case's Fee reference it is case data, so `CASE_CREATED`'s value rows hold it in full, as any field's value, and
  they are disposed with the case. `GovUkPayProperties.toString` hides the key. Tests use WireMock only.
- **The chart mounts `govuk-pay-api-key` in aat, demo and ithc**, so that vault secret must exist before the chart deploys
  there. Prod's Flux list omits it, so prod mounts no key and stays fail-closed.

### Staff guidance is edited here, and admin shows it (plan 20261218; `docs/GUIDANCE.md`)

V70's `deedpoll_guide`, `_version` (append-only by trigger; version 1 is the seed, with null attribution) and
`_draft` hold the 20 job cards admin used to ship as code. `domain/guidance`, `CaseworkerGuidanceController`,
`JudicialGuidanceController`; twelve operations counted apart as `GUIDANCE_PATHS`.
- **The 20 slugs are the whole set.** No route creates or retires a guide; an unknown slug is 404 everywhere. Only
  the title, summary and ordered blocks are editable. The access rule, contexts, order, stage and AAT-only marks stay
  in admin's code.
- **AAT-only is admin's filter.** `availability` is read-only: refused in any body, kept by a block's id wherever it
  moves, and the api never filters on it, because only admin knows the environment allowlist.
- Readers (`/caseworker/guidance…`, `/judicial/guidance…`) are any member of the area and never see a draft; every
  edit route is `EDIT_GUIDANCE`, checked before the body. Saves, publish, discard and restore check the draft's
  `revision` under `FOR UPDATE`, stale before no-op. Restore never publishes. Responses carry names, never subjects;
  audit entries carry field names, never text, and no error or log line carries guide text.
- `GuideContentRules` holds the limits and text rules (`@`, `http`, `[CONFIRM]`), which mirror admin's `guide.ts`
  (`GuideBlock`, `FORBIDDEN_TEXT`): change them together. `OpenAPIWriteBodies` publishes the same constants.

## Rules that break things silently if ignored

- **Filesystem document storage must never run in production; there is no bypass switch.**
  `DocumentStoreEnvironmentGuard`, imported by `DocumentStoreConfiguration`, allows exactly `aat`, `preview`,
  `demo`, `ithc`, `perftest`, or an empty `ENVIRONMENT_NAME` with `CLUSTER_NAME` absent for local use. A present
  but empty cluster name is not local. Profiles do not bypass the guard. Keep the chart's `ENVIRONMENT_NAME`
  binding with the guard; the preview override names `preview` even when Jenkins uses `global.environment=aat`.
  Inventory existing filesystem files before pod replacement; allowing non-production does not make disk durable.
- **Upload content checks precede persistence.** Keep `UploadContentPolicy.verify` in both `DocumentService`
  and `StagingPolicy`; new admission paths must not bypass it. PDF/JPEG/PNG/TIFF/DOCX are accepted declared
  types, not legacy `.doc`. Signatures and the PDF active-name tripwire are not antivirus or full parsing.
  DOCX package checks use bounded expansion and process-wide POI limits, set by `DocumentParserConfiguration`
  before reader beans are created at startup; never weaken them per request or defer them to a first upload.
  Log only fixed refusal categories, not names, bytes or parser diagnostics. See README for the exact limits.
- **The CDAM hash token is transient.** Keep it only while `Uploaded`/`AttachUncertain`; never log, project or
  publish it. An uncertain upload gets exactly one fresh upload within the same request (two sends total), then
  stays uncertain. There is no background retry or operator resume endpoint in 03a. The one exception is queued
  citizen evidence (plan 20261214-citizen-5a): `CitizenEvidenceAttachment` resubmits the attach event alone on a later
  run for an `Uploaded`/`AttachUncertain` row (`CdamDocumentUploads.attachQueued`), never a third send, and staff may
  reopen such a row with `POST /caseworker/citizen-evidence/{id}/retry`. On that path an event that never reached the
  submission (`NotSubmitted`) leaves the row `Uploaded`, not `Failed`.
- **`permanent=true` has exactly one sender: staff document deletion** (Steve, 2026-11-25;
  `docs/DOCUMENT-DELETION.md`). `storage/CdamPermanentDelete` sends it, only for a step of a document deletion request
  whose admission has already committed, and **directly, never after a soft delete**: dm-store's lookup hides a
  soft-deleted document, so a permanent delete after one never reaches the blob. Only its `204` is a receipt; a `404`
  proves nothing and is `NeedsAttention` `CDAM_PURGE_UNPROVEN`, never `Completed`. Everything else stays a soft
  delete: the internal `DocumentService.removeDocument`, upload clean-up and application deletion. Never send
  `permanent=true` from any other path or as a retry of a soft delete; only the dm-store team can arrange restoration
  of a soft-deleted document, and nobody can restore a permanently deleted one.
- **CDAM ships off by default.** `CdamOnboarding` refuses unconfirmed CCD identifiers and local/default CDAM
  endpoints when CDAM is enabled; only `test`/`cftlib` against loopback permit placeholders. These are local test
  profiles, never deployment profiles. The configuration check cannot prove external onboarding or staff access.
  Generated deeds and Notify retrieval now work locally on CDAM; existing-file migration remains 03c.
  Production cutover still requires onboarding, migration and the operator smoke. Read `docs/CDAM-RECOVERY.md`
  before acting on an uncertain document.
- **Prepared bytes are recovery evidence, not disposable drafts.** V26/V27 reserve one deed identity, checksum
  and input fingerprint per case before remote work. Retain its payload until Attached read-back verifies it;
  a failed final enqueue never authorises regeneration. The shared `DOCUMENT_STAGING_MAX_TOTAL_BYTES` cap
  also applies when owned staging is disabled. Zero refuses new preparations.
- **Owned staging is a trusted domain seam, and the citizen document routes are its one HTTP adapter.** V29 binds owner
  kind/ID, authenticated subject, operation UUID and original expiry; `CitizenDocumentService` establishes the citizen's
  draft ownership before calling it, and no other route may admit a stage. V66 adds `Queued` (`Staged` to `Queued` to
  `Promoting` only, its case and type never rewritten). Only Staged rows expire; Queued, Promoting and generated
  preparations retain their bytes. Admission, promotion and cleanup use short commits and preserve ambiguous outcomes.
  All production quotas, durations and cleanup budgets need release agreement. No retry extends expiry.
  Before disabling staging, quiesce its adapters/promoters and account for the stopped cleanup scheduler.
  Recovery, monitoring queries, rollout boundaries and 03c inputs are in `docs/CDAM-RECOVERY.md`.
- **cftlib stubs only dm-store.** Its fixture is compiled from `src/dmStoreStub/java` into `test` and `cftlibTest`;
  never add the whole `test.output` to cftlib's classpath, because its package scan would run the entire unit suite
  inside the CFT stack. Update the pinned spec, response provenance and stub together after a verified change.

- **A new write path must call `AuditTrail`, and a new write route must say what it records.** V36's
  `deedpoll_audit_event` holds who (the IDAM subject and display name), when, the `AuditAction`, the entity, the case
  and the field *names*, plus `detail` restricted to `AuditEntry`'s allowlisted keys; it holds no applicant data and
  is kept for 7 years. Two keys are staff-written free text, typed and checked: application deletion's `deletionNote`
  and document deletion's `documentDeletionReason`. They stay with the event for its 7 years and are not disposed
  with the case, which is why the user guidance tells staff to leave applicant details out. `deedpoll_audit_event_value` holds the before/after values (decision 5's text encoding, a
  row only for a changed field), which are applicant data disposed with the case, so `AuditTrail` refuses values on
  an entity with no case (saved queries, Gazette settings, process settings, the Masters list, bank holidays and batches record names only; process settings keep
  their values in V40's `deedpoll_process_settings_change`). `record` is
  `MANDATORY`: it joins the change's transaction, so a change whose audit insert fails rolls back, and it refuses a
  user write with no subject — only an explicitly system write uses `AuditActor.system()`. The one audit row not
  written through `AuditTrail` is `docs/deletion/confirm-cdam-purge.sql`'s `DELETION_CDAM_PURGE_CONFIRMED`: an
  operator's SQL, with no actor id and the operator's own name, field names only. Application code must not imitate it. Reads (`CASE_VIEWED`,
  `DOCUMENT_DOWNLOADED`, `DOCUMENT_PREVIEWED`; never lists or searches) go through `ReadAudit` in their own
  transaction: a case view fails open, a download or a preview fails closed. `AuditAction` is the vocabulary and has no DB check constraint; renaming one leaves
  seven years of rows under the old name. Every `POST`/`PUT`/`PATCH`/`DELETE` handler under `api.caseworker` and
  `api.judicial` carries `@AuditedAs(action)` or sits in `WriteEndpointAuditCoverageTest`'s four-entry exemption
  list (email preview, Gazette preview, saved-query selection PUT/DELETE); the annotation records nothing, so the
  test proves a route is classified, not that its service actually records — a service write that skips `AuditTrail`
  fails no test unless one is written for it. Never put a token, secret, session id, cookie or email address in an
  event, its `detail` or a log line.
- **The audit tables are append-only, with exactly two ways to delete.** Row triggers refuse UPDATE and DELETE on
  both tables unless the transaction-local `deedpoll.audit_disposal` is `on`, and TRUNCATE always. Only the
  `SECURITY DEFINER` functions `deedpoll_audit_dispose_case_values(case_id)` and
  `deedpoll_audit_dispose_events_before(cutoff)` set it, and each turns it off before returning; `EXECUTE` is revoked
  from `PUBLIC`. `DeletionFinalisation` calls `deedpoll_audit_dispose_case_values` for a completed application
  deletion request; nothing schedules `deedpoll_audit_dispose_events_before` yet. Never set the setting from application code
  to unstick a delete, and a case delete leaves its events (and, until disposal, its values). **Residual risk:**
  until a least-privilege runtime role exists, the api's own login owns the tables and can drop the triggers; they
  stop accidents, not a determined owner.
- **Authentication and authorisation failures are logged by `auth/SecurityEvents`**, with MDC keys `security.event`,
  `subject`, `path` and `reason` removed before it returns. `reason` is an OAuth2 error code or a fixed word, never
  token text or an error description. The entry point and access-denied handler on both chains wrap the existing
  ones, so status codes, bodies and `WWW-Authenticate` stay as they were; S2S refusals are not logged.
- **`RateLimitFilter` belongs to `securityFilterChain` only, directly after `AuthorizationFilter`, and is
  never a bean or an interceptor.** After authorisation, so a refused caller spends nothing and adds no row. It keys on the verified `sub` (never an address: staff share NAT egress, and
  a token with no `sub` shares `no-subject`). A `HandlerInterceptor` would run after `DispatcherServlet.checkMultipart`
  had already read the 25 MB body, and a `Filter` bean would be registered on every path, `ccdPersistenceFilterChain`'s
  included. **Nothing ahead of it may call `getParameter`**, because on a multipart request that parses the body,
  which is why the filter reads the raw query string. The six routes are in `RateLimitBucket`, written as the
  controllers write them, and `RateLimitRoutesTest` fails if one stops matching a handler. `OpenAPIRateLimits`
  publishes 429 from that same list. `OpenAPIForbiddenResponses` likewise publishes 403 on every `StaffArea.of` path
  (not `/`, `/me`, `security: []` overrides or an operation's own 403); admin's copied spec needs a refresh after it changes. `RATE_LIMIT_MODE` (`off`/`observe`/`enforce`, default `observe` in yaml and the
  chart) switches **only** the V37 budgets. **Three limits enforce from day one, whatever the mode:** the per-pod
  in-flight upload `Semaphore` (429, `Retry-After: 5`, released in `finally`), the per-case, per-template daily
  email cap in `CaseEmailService`, and the case list's transaction-local statement timeout. (Management information's
  own transaction-local statement timeout, `MiStatementTimeout`, `MI_STATEMENT_TIMEOUT`, default 10 s, is the same
  kind of limit and also always on.) (The preview conversion
  permit and the preview workspace slot are a fourth always-enforced 429, `PREVIEW_BUSY`, outside `RateLimitBucket`
  and published by `OpenAPIDocumentPreviews`; previews have no V37 budget.) The email cap answers
  409 rather than 429, and **the replay check comes before the cap**. At the cap, `replayOrRefuse` asks for this
  key's row and the exclusion-group occupant first and answers as `resolveRefusedInsert` would, so a retried
  `Idempotency-Key` is still 200 with `enqueued: false`. Reordering that turns a caseworker's retry into a refusal.
  No limit may refuse inside `outbox.drain()` or the linking sweep. A counter failure admits the request. Switch
  the mode per environment in flux and never in the chart default. See `docs/RATE-LIMITS.md`.
- **A deletion request (V48) is a fence, and a new reader or writer has to honour it.** `DeletionFenceSql`'s
  `@SQLRestriction` on `DeedPoll`, `Referral`, notes, witnesses, documents, notifications and CCD attempts makes every
  JPA read treat a fenced case as gone; a **native** statement that reads cases or referrals for display, work or a
  figure must add `DeletionFenceSql`'s predicate or read `LIVE_CASES` itself, or it exposes the case. A write that locks
  the case must ask after the lock (`DeletionFence.admits`, `findUnfencedByIdForUpdate`,
  `lockUnfencedForDeedPreparation`): a check in the statement that waited cannot see a request committed meanwhile.
  V49's deferred triggers refuse at commit any INSERT/UPDATE of a fenced case or child row (DELETE never), so a bulk
  statement that forgets the predicate fails for every case it touches. CCD's view and binding reads are native on
  purpose. Only `DeletionFinalisation` completes a request, in the worker's owned transaction after every external line
  is `Done`: `DELETE` only, audit values through `deedpoll_audit_dispose_case_values`, one `CASE_DELETED` under the
  request's own Delivery Manager. A finalisation that fails unexpectedly is retried, but each failure is counted
  (V53's `finalise_attempts`) and the `maxAttempts`th is `NeedsAttention` `LOCAL_FINALISATION_REFUSED`, not another
  retry for ever; `docs/deletion/requeue.sql` resets the count. A document removal leaves a V50 tombstone (`deedpoll_removed_document`) in its own
  transaction, so its best-effort unlink or CDAM soft delete is still inventoried; a new path that deletes a document
  row must write one too. The one exception is permanent document deletion: its `Completed` request is the evidence,
  and application inventory skips a tombstone whose id has one (`permanentlyDeletedDocuments`). A removed CDAM document holds its request at `CDAM_REMOVED_DOCUMENT_UNPURGED` until the
  dm-store team purges it and an operator runs `docs/deletion/confirm-cdam-purge.sql`, which writes (and audits
  `DELETION_CDAM_PURGE_CONFIRMED`) only when the ids it is given are exactly the request's pending ones.
  **Nothing permanent happens before `restorable_until`**, which admission freezes as the request time plus the
  `deletionGraceDays` process setting (1–90, default 14; V48's trigger refuses a change to it). `claimNext` repeats
  `restorable_until <= now` in its SQL, so a requeue or an edited `next_attempt_at` cannot start cleanup early; never
  drop that condition, and never let a worker step touch anything outside the database before it. Until then a
  Delivery Manager may restore (`POST /caseworker/application-deletions/{requestId}/restore`): only `Pending`,
  unclaimed, never attempted and before `restorable_until` (`DeletionRestoreRule`, repeated in
  `deleteRestorable`'s SQL), else 409 `CLEANUP_STARTED`/`RESTORE_WINDOW_CLOSED`. It refuses on an unlocked
  read first, then locks the **case, then the request** (admission's order; reversing it deadlocks with admission), the
  request `SKIP LOCKED`: the worker's finalisation locks request then case, and the window can close while a restore
  waits for the case, so a request somebody else holds is refused `CLEANUP_STARTED` and never waited for. It deletes the request, which lifts the fence, and records
  `CASE_DELETION_RESTORED` without the note. See `docs/APPLICATION-DELETION.md`.
- **A document deletion request (V51) is a fence for one document, and it completes exactly once.**
  `DeletionFenceSql.DOCUMENT_RESTRICTION` hides a named row from every JPA read, and V51's deferred trigger refuses at
  commit an INSERT/UPDATE of it or an email naming it. A writer that locks a document asks after the lock
  (`findUnfencedByIdAndDeedPollIdForUpdate`). Admission locks the case `FOR UPDATE`, then the document, and refuses
  `DOCUMENT_CHANGED` (the row's trigger-maintained `version`), `DOCUMENT_STORAGE_UNRESOLVED`, `DOCUMENT_SHARED` and
  `DOCUMENT_IN_USE`, whose sources are exactly a `Pending` email naming it under `EmailTemplate.documentKeys()`, an
  unverified deed preparation and a `Promoting` stage; a new queued consumer of a document's bytes must be added there,
  or deletion will race it. No lease and no lock around reads. Remote steps run outside any transaction, each outcome
  in its own commit; only `DocumentDeletionCompletion` deletes the row, under case, document then request, with one
  `DOCUMENT_DELETED` and one case note under the original requester. A receipt (`stepDone`) is kept whoever holds the
  lease; never reset a step to `Pending` to unstick a request, because the second answer would be a 404 that proves
  nothing. The recovery sweep is on by default and independent of application deletion's worker. The reason is never
  logged or echoed. See `docs/DOCUMENT-DELETION.md`.
- **A reference serial comes from one upsert, and never from below the floor.** `ReferenceCounterRepository`'s
  `allocateNextSerial` is a single `INSERT … ON CONFLICT DO UPDATE SET "lastSerial" = GREATEST(… + 1, :floor)
  RETURNING`, a selecting query rather than `@Modifying`, `MANDATORY` inside the create's transaction, so concurrent
  creates never share a serial and a failed create gives its serial back. The floor is
  `deedpoll.cases.reference-serial-floor` (`REFERENCE_SERIAL_FLOOR`, `ReferenceSerialProperties`, 1–99999, default
  and chart value 50001, Steve 2026-12-01): the Power App allocates from 00001 each year and migrated cases keep
  its references, so this service's range sits above it. A serial past 99999 is a 409 before the case is written,
  because a six-digit serial would not parse back. The Postgres test base sets the floor to 1, so most tests pin
  `…-00001`. Prod creation (`CASE_CREATION_ENABLED`) stays off until Steve re-enables it, after checking the floor
  against the Power App's current maximum.
- **Never edit `src/test/resources/reference/`.** It is a verbatim vendored copy of the
  specification, and the conformance tests read it as ground truth. If one of those files looks
  wrong, stop and report it — do not "fix" it.
- **Never edit a committed Flyway migration.** Add `V{n+1}__….sql`. Editing one breaks every
  environment that has already run it.
- **The deed templates in `src/main/resources/deed-templates/` are the court's wording, and the generator may
  only change the text inside their 30 and 13 content controls.** Both are Dynamics 365 Word templates: the
  values sit in `w:sdt` controls carrying an XPath data binding, not merge fields, so `DeedGenerator` replaces
  exactly two entries of the zip — `customXml/item1.xml`, rebuilt from scratch because the supplied one holds
  all 111 Dataverse elements with 17 of them stuffed with an escaped Word document, and the cached `w:t` text
  inside each control, because a reader that does not resolve bindings shows that instead. **Everything that
  can go wrong here goes wrong silently**: a data part in the wrong namespace, one template's `ds:itemID`
  written into the other (they differ), a control the mapping does not know, or the cached text left alone — all
  produce a deed that opens cleanly and prints blanks or field names. Hence the checks in `DeedControls` and
  `DeedGenerator.checkFields`, and hence `DeedGeneratorTest` verifies the output by evaluating each binding's own
  XPath with a real XPath engine rather than by re-reading what the generator was told to write. A template
  changed only in `deed-poll-admin` never reaches production; see that directory's `README.md`. **One case value
  can break the package on its own**: `DeedXml.escape` is the single escaper both halves share, and a character
  XML 1.0 cannot carry at all — a C0 control other than tab/LF/CR, or an unpaired surrogate — has no escape, so it
  is replaced with a space rather than written through. `DeedPollSchemas` validates these columns by length only,
  and the generator never parses its own output, so without that the deed would be stored, frozen onto a
  notification and emailed before anybody discovered Word would not open it.
- **Never invent a CCD identifier.** The case type and jurisdiction (`DEEDPOLL`) and system role
  (`deed-poll-system-update`) were confirmed for AAT's onboarding on 2026-10-16, and the chart sets them. Each is
  still one key under `deedpoll.ccd` in `application.yaml` defaulting to `DEED_POLL_PLACEHOLDER`, read only through
  `CcdProperties`, so a run outside the chart (local, tests) stays on placeholders and a grep still finds every one.
- **Never remove the `CoreCaseDataClientAutoConfiguration` exclusion** in `application.yaml`. The client's own
  auto-configuration adds a health indicator that calls data-store, and the unauthenticated `/health` aggregates
  every indicator, so a data-store outage would read as this service being down. `CcdConfiguration` registers
  `CoreCaseDataApi` instead.
- **Never define a `FlywayMigrationStrategy`.** The SDK's `DecentralisedFlywayAutoConfiguration` supplies one that
  runs its own `ccd`-schema migrations, with their own history table, before ours. A bean of ours replaces it
  without an error, the `ccd` tables are never created, and data-store's first callback fails in whichever
  environment first lacks them. `ConfigGenProfileTest` fails the build if one appears.
- **The CCD binding is written once and never overwritten.** `LinkDeedPollHandler.submit` runs inside the SDK's
  event transaction (`propagation = MANDATORY`), locks the record, and asks `CcdLinkRule.decide`: the same
  reference again is a no-op, a different one is a refusal, and a UUID in the payload binds nothing unless the
  record's live creation attempt is `Claimed` or `AwaitingConfirmation`. `ccdCaseReference` is mapped
  `insertable = false, updatable = false`, and its only writer is `DeedPollRepository.bindCcdCaseReference`,
  conditional on NULL. Recovery in `CcdLinkingService` is by **reading** the binding and CCD, never by clearing a
  binding or starting a fresh event: a fresh start-event token mints a fresh idempotency key in data-store and can
  create a second case for one record. What cannot be settled becomes `NeedsRepair`, visibly.
- **The linking sweep is off by default, and turning it on before onboarding fails every record.**
  `CCD_LINKING_SWEEP_ENABLED` defaults to `false`, and it is the **one switch for all three triggers** (plan
  20261201): the case list request (`CaseworkerReadController.cases`), the create (`CcdLinkOnCreate`, after
  `POST /caseworker/cases` has committed) and every pod's timer (`CcdLinkingTimer`, `CCD_LINKING_TIMER_INTERVAL`,
  default `PT1M`, which exists as a bean only while the switch is true). While it is false nothing calls anything in
  `ccd/`. Never add a second enable flag for one trigger: it could disagree with the first. The timer shares
  `spring.task.scheduling.pool.size` (`TASK_SCHEDULING_POOL_SIZE`, 4) with every other `@Scheduled` job; never drop
  it back to Boot's one thread, or a CCD stall in a linking run delays Gazette recovery and the Master emails too.
  In an environment whose CCD is not onboarded (no DEEDPOLL definition, no system user, or no data-store routing)
  every attempt fails before anything is created. Every trigger then spends a try on the oldest unlinked records, and
  within `CCD_LINKING_MAX_ATTEMPTS` tries each one is `NeedsRepair`. Nothing is created, so an admin can retry them all
  from scratch, but only one at a time. Switching it on is the last step of `docs/CCD-SMOKE.md`'s preconditions,
  not a default to flip in yaml. A refused try waits `CCD_LINKING_RETRY_AFTER` times its tries, capped at
  `CCD_LINKING_MAX_RETRY_AFTER` (`PT1H`), and the default 15 tries span about 8.5 hours, so a CCD outage of a working
  day leaves records `Pending`, not `NeedsRepair`; the sweep stops at the first `RETRY_LATER`, so an outage costs one
  try on the head record per run. Lowering the cap or the tries brings the timer's every-minute runs back to a pile of
  `NeedsRepair`. Every move into `NeedsRepair` is one WARN naming the attempt id only, after commit
  (`CcdCreationAttempts.announceRepair`); that is the line to alert on.
- **`submissionMayHaveReached` is committed before `submitCaseCreation`, and is never reset.** It is the only thing
  that makes `POST /caseworker/ccd-attempts/{id}/retry` safe. `CcdCreationAttempts.recordSubmission` writes it, and
  only ever writes true, on the worker's own `Claimed` row after `startCase`. If that write matches nothing, the
  claim was lost and nothing is submitted. A submission path that calls CCD before the write, or a statement that
  sets the flag back to false (including the retry itself), lets an admin re-send something that may already have
  created a case. The retry's SQL repeats the `= false` condition that `CcdLinkingRule.mayRetryFromScratch` states,
  so a stale read cannot slip past it. V23 backfilled existing rows to true for the same reason. Do not reset the
  flag to unstick an attempt.
- **`provenNothingCreated` (V24) is the flag's one exception, and it has exactly one writer of true.** A refused
  submission sets the flag too, so an attempt whose tries ran out on refusals would otherwise be stuck.
  `CcdCreationAttempts.exhaust` moves such a claim to `NeedsRepair` and sets the fact. It is called only from
  `CcdLinkingService.nothingCreated`, when the tries are used up. `retryFromScratch` accepts either condition, in
  `mayRetryFromScratch` and in its SQL. `reconcileAgain` keeps the fact, because reconciliation never submits.
  `retryFromScratch` clears it: the fresh run of claims must earn its own. It is safe only because `release` and
  that retry are the only ways back to `Pending`. A new path into `NeedsRepair` must not set it, and a new way back
  to `Pending` would make it unsound.
- **Three callers link records, and every one is outside any transaction.** `CaseworkerReadController.cases` calls
  `CcdLinkingSweep.sweep()` after the response is computed and after `outbox.drain()`; `CaseworkerCaseController.create`
  calls `CcdLinkOnCreate.linkCreated` after `DeedPollService.create` has returned and committed; `CcdLinkingTimer.run`
  calls `sweep()` from the scheduler. The sweep commits each claim before CCD is called, and data-store's callback has
  to read that claim and lock the record. Inside a caller's transaction the claim is not yet committed, so the callback
  cannot see it and binds nothing. That includes a `TransactionSynchronization.afterCommit` callback, where the
  create's transaction is still bound to the thread, which is why the create links from the controller. `sweep()`,
  the timer and `linkCreated` throw `IllegalStateException` when a transaction is active, rather than logging it away.
  None throws anything else into its caller: CCD failures are logged in fixed prose, by exception class name only.
  **The link after a create never changes the create's answer**: it waits at most `CCD_LINKING_ON_CREATE_MAX_WAIT`
  (`PT5S`, inside admin's 10-second create timeout and at most `CCD_LINKING_SWEEP_MAX_DURATION`) on a pool of
  `CCD_LINKING_ON_CREATE_MAX_CONCURRENT` (4) per pod, carries on after the answer, and a full pool leaves the record to
  the timer. Every pod runs the timer; claims and leases make concurrent sweeps safe. The repair endpoints are
  non-transactional for the same reason.
- **A new CCD field is declared in three places, and the build names only one of them.** `DeedPollCaseData` and
  its grants in `DeedPollCaseType`, the projection `DeedPollCaseView` composes from (`CcdCaseProjection` and
  `CcdDocumentProjection`, read by `DeedPollRepository` and `DeedPollSupportingDocumentRepository`), and the pinned
  JSON under `src/test/resources/ccd-definition/`. `DeedPollDefinitionTest` fails on the definition; a field left out
  of the view reads as null through CCD, and nothing fails unless `DeedPollCaseViewTest` is taught it.
  Keep the definition minimal: `DEED_POLL_SYSTEM` holds CR on `linkDeedPoll` and its
  two fields, CRU on the case type, the state and `updateSupportingDocuments`, and D on `supportingDocuments` alone,
  through `SupportingDocumentsAccess`, because data-store checks D for a removed collection item and a D on the event
  would be carried onto the state. `DEED_POLL_READER` holds R only on the case type, Registered state and
  supportingDocuments, mapped from the five staff roles. It holds no events, history or identifier fields.
  The one deliberate growth since is Retain and Dispose (plan 20261118): `DEED_POLL_SYSTEM` also holds CRU on the
  platform `TTL` field (`TtlAccess`), the `PendingDisposal` state and the SDK's two events `MarkForDisposal`
  (`Registered` to `PendingDisposal`) and `ConfirmDisposal` (both `TTLIncrement` 0, admitted by
  `DisposalEventsHandler` only for a deletion request ready for CCD), and `updateSupportingDocuments` now starts from
  `Registered` rather than `*`. `DEED_POLL_READER` gets nothing on `PendingDisposal`.
  The test refuses growth that was not deliberate.
- **The case's documents are its `Attached` rows, and the document event's handler is what attaches them.**
  `SupportingDocumentsHandler` moves a row to `Attached` inside the event's transaction (`attachedOnTheCase`, only
  when the payload URL's id equals the row's `cdamDocumentId`), so the SDK's snapshot shows it and a lost answer is
  settled by reading the row: `CdamDocumentUploads` reads `stateOf` after **every** failure before calling anything
  `Failed` or uncertain. The view never projects the hash token and never projects a non-`Attached` row. A delete sends
  the event again with the rest, after the commit and ahead of the soft delete, best effort.
- **No live calls to CCD, CDAM, IDAM or payments in any test.** WireMock only (`StubIdam`, `StubS2s`); there are
  no credentials. The one exception is `cftlibTest`, which runs CCD in-process on placeholders and is local only.
- **No secrets.** Everything by environment variable, with a non-working default.
- **The outbox must run outside any caller transaction.** `NotificationDeliveryTransactions` commits claims,
  send-start and outcomes separately; document reads and Notify calls run outside them. Owner UUID plus attempt
  generation and an unexpired lease fence send-start and settlement. Expired pre-send claims consume the eight
  attempts; a row with `sendStartedAt` is never automatically delivered again unless a known temporary refusal
  was committed. Unknown sends stop as `Failed`/`TECHNICAL` for investigation (ADR-0007). Outcome plus its one
  failure note commit atomically; a later failure cannot undo an earlier send. `EmailNotes` keeps the note bounded
  so it cannot prevent settlement. Do not reset evidence to unstick a row. Old drain binaries must be fully stopped
  before V28/new workers, and cannot resume on this ledger without reviewed reconciliation. See `CDAM-CALLERS.md`.
- **Every email event puts exactly one marker on the Notes grid** — one on a fresh enqueue, one on the transition
  *into* `NotificationState.Failed` (the transition, not a `PERMANENT` verdict, which would miss the
  exhausted-retry route), and none for a transient failure or an idempotent repeat send. A new send or settle path
  that skips the note leaves the case's only timeline silent and no existing test fails.
- **`NotificationRepository.enqueue` names no `ON CONFLICT` target, so it infers *every* unique index on
  `deedpoll_notification`.** Three of them can refuse a row — V19's `("deedPollId", "requestId")`, V15's partial
  `("referralId", "exclusionGroup")` and V20's partial `("deedPollId", "exclusionGroup")` over the groups
  `EmailExclusionGroup.exclusivePerCase()` names — and `ON CONFLICT` takes at most one inferred target, so naming
  any of them would let the others raise `DataIntegrityViolationException` and mark the caseworker's transaction
  rollback-only. The price is that zero rows now has four meanings, resolved by *reading* in
  `CaseEmailService.resolveRefusedInsert` in a fixed order: this case's row for this request id (an idempotent 200,
  or a 409 if its content disagrees), then the referral's exclusion-group occupant (200 for the same template, 409
  for the contradictory one), then — only where the referral is null and the group is exclusive per case — the
  case's occupant (the same two answers in the case's words), otherwise `IllegalStateException`. **A fourth unique
  index added without teaching that method turns an ordinary conflict into a 500**, and nothing fails the build to
  say so. Which of V15's and V20's scopes applies is stated in Java exactly once, in
  `CaseEmailService.occupantOfTheGroupSlot`, because the availability check and the refusal must agree; the enum
  flag and V20's `IN` list state the same fact twice and `EmailExclusionGroupTest` holds them together. The
  index-existence check a named target used to buy is gone too: `NotificationRepositoryTest` against real Postgres
  is the only place any conflict clause executes, and explicitly Docker-free local runs do not run it.
- **A deed is generated once per *case*, and which `DeedPollType` takes which deed is stated once.**
  `DeedDocumentTypes.caseTypes` is the one statement; `DeedRouting.deedFor` searches it, `FormsForCompletion` is the
  only place a `DeedTemplate` meets an `EmailTemplate`, and a second copy of the adult/minor lists is how an
  applicant swears the wrong legal instrument. `DeedDocumentService.storeDeed` looks across *both* deed types and
  **refuses** when the case holds the other one — it neither regenerates (the stored deed may already be signed in
  wet ink) nor hands the wrong one back (the caller is about to email it under the other deed's covering words).
  That contradiction is reachable, which is why it refuses rather than warns: V20's index, like V15's, excludes a
  `Failed`/`PERMANENT` row, so a case whose first forms email failed permanently and whose type was then corrected
  is offered the other one with nothing in the outbox in the way. Where the outbox *can* see the contradiction it
  gets first say, so `CaseEmailService.deedDocumentId` reads the group slot before generating anything and the
  caseworker is shown the same sentence the Email tab greyed the option out with. The deed's
  `DeedPollSupportingDocumentType` row is **seeded by V39 under the business's name ("Change of Name Deed (LOC020)",
  "… for a minor (LOC022)"), created on first use if missing, and found by name**, and `DeedDocumentTypes.legacyName`
  (the pre-V39 "LOC020 Change of name deed") is still matched for one release, so a row an old pod wrote mid-deploy
  is not missed. Because the row is real, `GET /caseworker/document-types` publishes it and the upload endpoint takes
  it as any other `documentTypeId`. So **the name cannot tell a generated deed from a caseworker's upload filed under
  it** — and the obvious thing to file under "Change of Name Deed (LOC020)" is the signed deed coming back. The direction
  decides: the court's deed went `Outgoing`, and `storeDeed` refuses anything else under a deed's type in the same
  words, because answering with it would email the applicant their own returned paperwork as the deed to swear.
  `existingDeed` still reads **both** directions on purpose — narrowing the query would hide a generated deed whose
  direction a caseworker patched, and the next send would store a *second* legal instrument, which is the one
  failure the generate-once rule exists to prevent. Refusing costs one correction; a sworn deed cannot be undone.
- **A read-only `@Transactional` method that throws still poisons a participating caller transaction.**
  `DocumentService.downloadDocument` uses a short read template and throws refusals after it, keeping remote
  reads outside database transactions. The drain now rejects an outer transaction and commits only the local
  claim/outcome steps. Do not wrap a document read or the drain in a new outer transaction.
- **A preview is a read, never a derivative, and its order is fixed.** `DocumentPreviewService` refuses an active
  transaction, runs the caseworker or judicial scope check, then the allowlist, then opens the source, recording
  `DOCUMENT_PREVIEWED` (fail-closed) before `store.open` under the caller's own token, then takes a workspace slot
  (`DOCUMENT_PREVIEW_MAX_CONCURRENT_PREVIEWS`, any format, held until the response's scratch is deleted, so the pod's
  scratch is bounded) and spools it whole; **only then** does `PreviewRenderer` check the DOCX converter is
  configured and take the conversion permit. So a refused
  source keeps its own 404/403/502 (never `PREVIEW_BUSY`/`PREVIEW_UNAVAILABLE`, and one audit row, as a refused
  download leaves), and a slow store read holds no permit; moving either check ahead of the read undoes both. Never
  the system reader, and never as a fallback for a refused read. The 25 s budget does not bound a stalled store read,
  which keeps the store client's timeouts as a download does. **PDF originals and Docmosis output are never parsed**
  (no PDFBox `Loader`, and `PreviewBoundaryTest.nothingParsesAPdf` fails the build if preview code reaches it): `PdfRenderer` checks `%PDF-` and a trailing `%%EOF` only and serves the file as it is, so
  `max-pages` (100) is enforced here only for JPEG/PNG/TIFF (`PreviewFormat.countsPages`) and by the admin viewer
  for the rest; a PNG is read with metadata ignored, so its text chunks are never inflated. Do not reintroduce a parse
  "just to count pages": that is the heap-exhaustion finding of
  `docs/plans/completed/20261023-document-preview-review-fixes.md`. Likewise a tiled TIFF frame's declared tile is
  held to `max-frame-pixels` before decoding (a strip is clipped to the frame by the JDK, so it is not checked),
  **no `ImageIO` call touches a TIFF until `TiffStructure` has passed it** (plain bounded reads: magic 42 only, at
  most `max-pages` directories, none named twice, 1–64 entries of the 13 TIFF 6.0 types each, every payload inside
  the file and header, tables and payloads all disjoint, so aliased entries cannot multiply the JDK's directory reads, and every
  strip/tile byte count added to the same file-sized total, because the decompressors read what each count declares;
  SubIFDs refused, EXIF/GPS/Interop bounded identically; `PreviewRendererTest.structureRefusedBeforeImageIo` proves
  it with a static mock), **JPEG-compressed TIFFs (Compression 6 and 7) are deliberately not previewed** and answer
  `PREVIEW_INVALID_DOCUMENT` (download the original instead; enabling them is a reviewed change, not a fix —
  `docs/plans/completed/20261023-document-preview-review-fixes-3.md`), and nor is JPEG data under any other
  compression: `TiffStructure` refuses `JPEGTables` (347) and tags 512–521 in every directory, and a frame without
  `ImageWidth`/`ImageLength`/`SamplesPerPixel`, because the JDK reader recovers those by parsing the JPEG stream
  outside the byte accounting (`docs/plans/completed/20261024-document-preview-review-fixes-4.md`), a TIFF's orientation comes from `TiffOrientation`, never
  `getImageMetadata` (a DOM copy of every strip offset; `PreviewBoundaryTest.noImageMetadataTree`); and the Docmosis
  body is one-shot, so OkHttp cannot resend it on a `503 Retry-After: 0`
  (`docs/plans/completed/20261023-document-preview-review-fixes-2.md`). The request thread does the conversion and
  releases the permit in its own `finally`, so a slot
  is never free while it is still converting; a caller who disconnects mid-conversion is noticed only when the PDF is
  written, so the 25 s budget is the only bound on abandoned work. Nothing is cached or stored; each request's `preview-*` scratch directory is deleted on
  close. `DocumentFileResponses.writePreview` writes the servlet response itself, because a `Resource` body lets
  Spring answer `Range` with a partial `206`. A preview client sends `Accept: application/pdf`, so **every handler
  that can answer a preview presets `application/json`** (the preview, 404, 401, 403 and upstream-failure handlers);
  a new one that negotiates loses its body and becomes a 500. The chart mounts `docmosis-access-key` and sets
  `DOCMOSIS_URL` per environment (prod's host, `docmosis.platform.hmcts.net`, has no environment segment, from 0.0.31),
  so a prod DOCX preview needs infra's prod copy of the key first; see `docs/DOCUMENT-PREVIEW-SMOKE.md`.

## Conventions worth knowing before writing code

- **Column names are mixed case** (`newForename`), because the reference schema's are. That is why
  `spring.jpa.properties.hibernate.globally_quoted_identifiers: true` and
  `PhysicalNamingStrategyStandardImpl` are load-bearing: Boot's default strategy would rewrite them
  to `new_forename` and stop finding them. Enum columns also need
  `@JdbcTypeCode(SqlTypes.NAMED_ENUM)`, or Hibernate sends the value as an integer ordinal.
- **Gazette audit tables (V31) use explicit snake_case table and column mappings**, unlike the ported
  mixed-case schema. Their restrictive foreign keys preserve membership; case deletion returns a conflict.
- **Gazette request evidence (V34) is separate from successful V31 history.** `GazetteRequestLedger`
  owns short committed transactions and cannot join a caller transaction. Preparing/Sending block case
  PATCH; every request membership prevents deletion. NotSent releases the reservation; Uncertain/Sent
  retain it. Repeated keys grant no delivery claim or generation inputs. Production admission verifies
  the preview token under the case locks and captures immutable mapped spreadsheet values. `GazetteDelivery`
  prepares every file and commits Sending before the single Notify call. A lost commit acknowledgement grants
  no send authority; uncertain remote/local outcomes never allow resend. `GazetteNotify` reuses the SDK's local
  encoding/authentication/parser through dedicated non-replaying, bounded HTTP, because the SDK transport has
  no public timeout/retry controls. Do not replace it with `NotificationClient.sendEmail` without equivalent
  evidence. Recovery runs every minute, at most 25 rows, independently of `GAZETTE_ENABLED` (default false).
  Never expose ledger projections, claims, file values or provider responses as HTTP DTOs. **The prepared workbooks are
  kept** (`deedpoll_gazette_request_file_content`, one row per batch and kind): `startSend` writes the bytes in the
  transaction that commits Sending, so a batch that cannot store them never sends, and a NotSent batch holds none. A
  row's checksum equals the file evidence's SHA-256 and `expires_at` is the send time plus
  `GAZETTE_FILE_RETENTION_DAYS` (90, 1 to 365, start-up fails otherwise); a resend never moves it. `GazetteFileExpiry`'s
  sweep (`SKIP LOCKED`, on by default, `GAZETTE_FILE_EXPIRY_*`, independent of `GAZETTE_ENABLED`) deletes expired rows
  and reads refuse an expired row first. **A resend is its own record** (`deedpoll_gazette_resend`, `GazetteResends`,
  `POST /caseworker/gazette-notices/{batchId}/resends`, `ACCESS_GAZETTE`; a Team leader reads the current recipient and revision from `GET …/resend-recipient`, because the settings read is Delivery Manager only): only a Sent batch, one live resend per batch,
  recipient revision checked, its recipient, template, reply-to and retention frozen at its own admission, ADR-0007
  rules for the one Notify call (only 400/403/429 are `NotSent`; everything else and any expired lease is `Uncertain`
  and never retried), settled by `GazetteRecovery` too. **A resend never writes the batch's own row, its reservations,
  V31 history or any case's `dateNoticeSentToLondonGazette`**; it writes its own row, one case note per case and
  `GAZETTE_NOTICE_RESENT`. See `docs/GAZETTE-RECOVERY.md` before investigating an uncertain request.
- **A new Gazette batch is three plain workbooks, one per non-empty `GazetteGroup` of `GazetteLayout.THREE_SHEETS`**
  (plan 20261215, Steve 2026-12-15, replacing plan 20261205's four): in the order Adult (`adult-not-referred`), Adult
  referred (`adult-referred`) and Minor (`minors`, `gazette-minors.xlsx`, `minors_spreadsheet`: every minor, referred or
  not, in the minor layout's 20 columns with no referral marker); an empty group has no file and reads `None in this
  batch` in the one email. `minors` is not the legacy `minor` kind, so a stored kind always says its layout (V68).
  **A four-sheet batch is resent as sent**: `GazetteLayout.of` reads the stored kinds, and a four-sheet batch's stored
  files go under `NOTIFY_TEMPLATE_GAZETTE_FOUR_SHEETS` (`gazette-four-sheets`, `GazetteConfiguration.forLayout`) with the
  four placeholders, never regrouped; that id is read only by such a resend, so unset it never stops a new batch. An
  adult-only batch reads as three-sheet (both templates label adult files alike); a legacy or mixed batch is
  `FILES_UNAVAILABLE` before configuration is read. The caller never chooses a template. **Referred**
  (it decides only an adult's sheet) is frozen at admission by `GazetteRequestRepository.referred`: the latest directed (`Decided`/`Closed` with a
  `decision`) referral, by `decisionDate` then id, is referred when `Approved`; **only a case with no directed referral
  follows its legacy `masterDecision`**, because V7 left every migrated referral Closed with a NULL decision and
  querying referrals alone would put migrated approved cases in the not-referred files. It is a plain read under the
  case locks, never `FOR UPDATE` (a referral write takes the referral lock first), and is hashed in
  `GazetteConfirmation`, so a direction changed after preview is `SELECTION_CHANGED`. The files are **plain `.xlsx`**
  (plan 20261207, Olu Adedeji 2026-12-07, ADR-0014): GOV.UK Notify refuses an open-password workbook, so Notify's
  download link, email confirmation and expiry are the protection. Nothing encrypts, stores, logs or emails a password;
  the stored SHA-256 and evidence are of the generated bytes, the personalisation has no `password` key, and V60's
  `file_password` stays as an unused nullable column (V60's check was dropped by a later migration). Never send
  anything but `.xlsx`. `NOTIFY_TEMPLATE_GAZETTE` is the three-sheet template for every new batch;
  `adultCount`/`minorCount` stay totals.
- **A case's Gazette publication is a three-way choice, derived and writable, and one rule decides what is withheld**
  (plan 20261204, Steve 2026-12-04). `gazettePublication` (`Publish`, `DoNotPublish`, `Customise`) has no column: it is
  derived from the stored `publishToLondonGazette` (still the ready list's, the forms email's and the notice-date
  gate's fact) and V59's `gazetteCustomised`, and its writer sets both; a patch with only the old boolean still works
  and a contradicting pair is a 400 on `gazettePublication`. `gazetteCustomised` is a column but deliberately not a
  readable field (a named exemption in `DeedPollColumnsTest`). `gazetteDetails` is an `integer[]` of the sheet columns'
  fixed `GazetteColumn.code`s (1 to 27, but the sheet has no column 27: Applicant Email was removed altogether, the adult file
  has 26 columns and the minor 20, and a stored tick for 27 stays valid and does nothing): **never renumber**, stored
  values are these integers. `GazettePublicationRule`
  is the single rule, used by both `GazetteInput.from` (a withheld column is a blank cell; layout and template are
  unchanged and the values stay frozen at admission) and `gazetteWithheld` on the detail response, so the two cannot
  disagree and admin never restates it. For `MinorTransgender` the old and new forename and middle name are always
  withheld, whatever is chosen or ticked (a behaviour change); an adult transgender case has no rule and the caseworker
  unticks the first names. `GazetteChoiceGate` clears and trims the merged record (Do not publish clears both, Publish
  clears the ticks, Customise drops ticks the type cannot publish) and Customise with no usable tick is a 400 on
  `gazetteDetails`. The preview's confirmation digest covers every cell, so a change that alters the sheet refuses with
  `SELECTION_CHANGED`. Nothing is projected to CCD. **Deploy order: this api before admin's Enrolment tab.**
- **Flyway owns the schema; Hibernate validates against it** (`ddl-auto: validate`). Entities are
  checked against the migrations, never the other way round.
- **A patch is three-state: absent / null / value.** Omitting a field leaves it alone; an explicit
  null clears the column. A record of nullable components cannot express that, so the idioms are
  `DeedPollPatch` (a keyed map), `PatchField<T>` and `Optional<T>` — never nullable fields. `DeedPollPatch`
  also places no *type* constraint on its values: a value may be a domain type or the text a form
  produced, so read one through `DeedPollFields.asType` rather than casting.
- **Never return an entity from a controller.** Separate request and response DTOs per operation
  under `api/…/dto`.
- **The judicial surface is scoped by visibility, not by the case.** A caseworker read names its parent
  (`/caseworker/cases/{id}/…`); a judicial URL carries a referral id and no case id at all, so
  `JudicialReferralService.visibleTo` stands where the parent id stands — this judge's own `Claimed`/`Decided`
  referrals, by `claimedById`/`decidedById` — which `GET /judicial/referrals/mine` is the list of, ordered by `findOwnedBy`: `Claimed` before
  `Decided`, urgent first within `Claimed` only, then oldest `coalesce("assignedAt", "claimedAt", "createdOn")` (the
  day it was sent or last reassigned, so a pre-V43 row still orders), then `id`. **There is no
  pool** (D2): an `Open` referral is waiting in the office's queue to be sent and is visible to no judge, and an assigned
  referral whose Master is not yet linked is visible to nobody until linking. `GET /judicial/referrals` answers an
  empty page and it and `POST …/claim` are `deprecated` for one release, because today's admin still calls them; do
  not 404 them, a later contract step removes both. Anything else is **404**,
  in the same words an unknown id gets; the only 403 is the `Role.JUDICIAL` gate. Its eight operations must not
  reuse a caseworker DTO, and an ArchUnit rule fails the build if one does. Every new judicial read or write goes
  through `JudicialReferralService.visible`, so a closed or withdrawn referral is that same 404.
- **The judicial application view is narrow by decision of 2026-10-27, and still not a case.** Master Sullivan's
  feedback (Steve, 2026-10-27) took the 2026-10-19 whole-application view back to what a Master asked to see, and Steve
  chose to narrow the data, not only the page: `JudicialApplicationView` is `displayReference` (admin's caption), the
  new and old names, `type`, `nationality`, `nationalitySection`, `nationalitySectionOther`, `parents` (**only on a
  minor's application**, `DeedPollValidation.isMinor`, whatever the row holds) and `documents` as `JudicialDocument`
  (only rows `DocumentService.readableDocuments` would serve). `JudicialReferralDetail` carries **no `caseNotes`**, and
  `JudicialReferralService` reads neither notes nor witnesses for it. **Excluded, and pinned by
  `JudicialApplicationViewTest` over every judicial DTO:** the case `id` and `referencenumber`, payment and refund data,
  the office's processing record, and everything the narrowing removed (state, privacy, urgency, contact and
  representative details, the minor's age and date of birth, declaration and workflow dates, the previous system's
  referral fields, witnesses, case notes). `ConfirmationSecurityTest` pins that the confirmation note no longer reaches
  the deciding Master. Never add a field by choosing; it is the business's call.
  Opening a referral records `CASE_VIEWED` (fail-open); `GET /judicial/referrals/{referralId}/documents/{documentId}/file`
  records `DOCUMENT_DOWNLOADED` (fail-closed) and answers with `api/DocumentFileResponses`, the caseworker download's
  own headers. The judge a referral is visible to can open its documents; no judge can open an `Open` one's.
- **The directing judge may revise or withdraw their direction until the office closes the referral.**
  `PUT /judicial/referrals/{referralId}/direction` (the `POST`'s body and validation) and
  `POST …/direction/withdraw` (no body) both require `Decided` with `decidedById` = caller, decided by
  `ReferralService.requireDirectedBy` **under the row lock**, which re-asks `visibleTo` so a close that commits
  first makes the judge's write a 404; any other visible referral is 409. Revise replaces the decision,
  `directionsText` and `changesToStandardPublication`, moves `decisionDate` and keeps `decidedBy`/`decidedById` as
  first signed. Withdraw returns the referral to `Claimed` with the direction columns cleared, owned by whoever its Master is linked to now (the same judge unless an email change unlinked them), and the judge
  directs again with `POST`. Both set V38's `directionChangedAt`, which is **never cleared** and is the caseworker's
  flag (with a case note from `ReferralNotes`), record `REFERRAL_DIRECTION_REVISED`/`_WITHDRAWN` with old and new
  values, and recompute both read-models. No email, and no Gazette code changes. **A withdrawn direction is a live
  assignment again:** withdrawal restarts the processing window (`assignedAt` = now, keeping the cap's window), and
  if the judge does not direct it within it, `unassignOverdue` returns it to the office like any other assignment.
  That is deliberate and published in withdraw's OpenAPI description; do not special-case the sweep.
- **A minor's referral says what kind it is, as `Minor*` reasons beside `Minor`.** Master Sullivan's feedback (Steve,
  2026-10-27) added eight `ReferralReason` members marked `isMinorDetail()`: `MinorTransgender`,
  `MinorParentalConsent`/`MinorNoParentalConsent`, `MinorStepparentConsent`/`MinorNoStepparentConsent`,
  `MinorCourtOrder` and `MinorAged16Or17Consented`/`MinorAged16Or17NotConsented`. They are reasons, not a new field,
  so they need no migration. `ReferralSchemas.parseCreateReferral` accepts one only beside `Minor` and refuses both
  halves of a pair (`CONTRADICTORY_MINOR_DETAILS`), and **refuses `Minor` alone**: it was accepted for the one
  release in which the admin beside it could still send it. A referral raised before that keeps its bare `Minor`,
  because the rule is checked only on a create. Never rename a member; the names are the stored form. **Each
  member's `label()` is the admin screens' wording** (Steve, 2026-10-27), and `ReferralNotes` writes reasons with it, folding the details into
  `Minor` ("Applicant is a minor: Transgender, Have parental consent; Other"), so change a label in admin's
  `REFERRAL_REASON_LABEL` and here together. Notes written before that keep the raw names; nothing parses note text.
- **The Master's Gazette answer is "changes to the standard publication", not "publish".** Master Sullivan's feedback
  (Steve, 2026-10-27): the direction asks "Are there any changes to the standard publications in the Gazette?", and
  Yes means do not publish, or publish only as the direction text says (the last name only, for example). V41 renamed
  the referral's `publishToGazette` to `changesToStandardPublication` and **inverted** every stored answer; the audit
  trail's earlier rows and the case notes already written keep the old name and wording. `ReferralSchemas` requires
  `directionsText` when the answer is Yes. **On `Rejected` the answer is not asked** (Steve, 2026-12-02): the applicant is
  first contacted with the decision and asked whether to proceed, so `parseDirection` reads the decision first and, for
  `Rejected`, neither requires nor validates the answer and stores null (an answer sent is discarded; directions stay
  optional). Null means unanswered and must never read as "No"; a rejection's note names no Gazette answer. A missing or
  invalid decision still reports a missing answer. **The one-release alias is gone:** `publishToGazette` was accepted inverted
  and published deprecated while the admin beside this api still sent it, and the contract step removed both, so a
  body sending only it is now refused for want of the answer. Do not assume every stored Yes has directions: the old
  admin could record Yes with none during that release. The case's own `publishToLondonGazette` is a different fact
  and is untouched.
- **The referral process settings are stored, and read on every decision.** V40's singleton, extended by V42, holds
  the processing window (`referralClaimExpiryMinutes` on the wire, a name kept for admin: how long a Master has to
  give a direction, 1–30 days, seeded 7), the reminder interval (1–168 hours, 48), the window cap (`windowCap`, V46's rename
  of `masterWindowCap` with no alias: the most referrals sent in one window across every Master, 1–100, 10) and the morning and afternoon windows (`HH:mm` on the quarter hour, `Europe/London`, 07:00–10:30 and
  14:00–14:30, each start before its end and the morning end before the afternoon start), and V50's
  `deletionGraceDays` (1–90, default 14, optional on the PUT; read through `deletionGracePeriod()` at each deletion
  admission and frozen onto the request, so a change affects only new requests), and V58's `draftRetentionDays` (1–90, default 30, optional on the PUT; read through `draftRetention()` at each citizen draft save, which stores `expires_at`, so a change affects only later saves), and V64's `feeAmountPence` (1–100,000 pence, **NULL until a Delivery Manager sets it, with no default**, optional on the PUT; read through `feeAmountPence()`, an `Optional`, at each citizen payment start and frozen onto the payment, so a change affects only later starts; a nullable setting is compared with `Objects.equals` when changed fields are worked out). `ProcessSettingsService`
  reads them through `processingWindow()`, `reminderInterval()`, `windowCap()` and `referralWindows()` with no
  capability check and no cache; `ReferralService` asks `processingWindow()` once per `unassignOverdue`, so a
  Delivery Manager's `PUT` applies at once. Never cache them or reintroduce a property default, and a missing row
  fails the caller rather than guessing. The six V42 keys are **optional on the PUT for one release** so today's admin,
  which sends only the window and `revision`, keeps working; an absent key leaves its column alone. V42 re-seeded the
  window to 7 days only at revision 0, and raised a chosen value below a day to 1440 with a history row attributed to
  the service account. Values go in `deedpoll_process_settings_change`, one row per changed field, never in the audit
  trail (no case owns them). F1's queue and batch send read the cap and the windows; D3's `MasterReminders` reads the reminder interval on every run.
- **A referral waits in a queue, and a Team leader or Delivery Manager sends it to a Master in a window.** F1
  (Steve, 2026-10-29/30, replacing D2's choose-a-Master-on-create) reuses the states rather than adding a Postgres enum
  member: `Open` is *waiting to be sent*, `Claimed` is *sent to a Master* (`claimedBy` the Master's name, `claimedById`
  their linked subject, null until linked, `assignedAt` when sent or last reassigned, `windowDate`/`windowSlot` the
  window it was sent in). **Raising takes no Master**: `CreateReferralInput` has no `masterId` (a body carrying one is
  stripped as any unknown key is), every create is `Open`, and its note says it is waiting to be sent. The queue,
  the send and reassignment all need `ALLOCATE_REFERRALS`, checked **before** the parameters or body are read.
  `GET /caseworker/referral-queue` (`ReferralQueue`) pages `state=Open` (urgent, oldest `createdOn`, `id`) or
  `state=Claimed` (oldest `coalesce("assignedAt", "claimedAt")`, `id`) across every case in the database, and its
  `window` envelope is `current` (`ReferralWindows.openAt`, start inclusive, end exclusive, never on a non-working
  day), `next` (`nextToOpen`, strictly after), `cap`, `sent` and each **available** Master's `sentInWindow` (by current holder: a reassigned referral counts under its new Master). Rows carry
  no subject or email. **`POST /caseworker/referral-queue/sends`** (`@AuditedAs(REFERRAL_SENT)`) is one transaction in
  which any refusal writes nothing, in a fixed order: the shape (`allocations[i].…`, 1–100 entries, no referral twice),
  then 409 outside a window naming the next one in words, then `ReferralWindowLocks.lockForSending` (a
  transaction-scoped advisory lock on the window, taken **before any row lock**, so a second sender counts what the
  first committed), then the referrals `FOR UPDATE` in `id` order, then the new allocations' Masters
  (`findAssigneeForUpdate`) in id order — keep that order everywhere, or two sends deadlock. Then 409 on each
  `referralId` neither `Open` nor a **replay** (already `Claimed` by the same Master in this window, which is skipped,
  so a lost answer can be sent again), 400 on each unknown or unavailable `masterId`, then the cap: `sent` in the
  window plus the new ones must not pass `windowCap()`, else 409 with the room left and the excess in words. **A
  window's count is every referral sent in it except any since withdrawn** (A-2, changed by Steve 2026-10-30: a
  withdrawal gives its place back; a direction or reassignment does not, and both counts bind `Withdrawn` as a
  parameter, because a JPQL enum literal renders a cast to a type Postgres does not have), and a body of
  replays only skips the cap. Each new one is stamped by `ReferralService.send` (`MANDATORY`: the columns,
  `remindersSent` 0, one "sent to {Master} by the office" note, one `REFERRAL_SENT` event with `state`, `claimedBy`
  and `assignedAt`, never a subject, and both read-models), and one `SENT` email row per Master with a new referral.
  **Reassignment** (`PUT /caseworker/cases/{id}/referrals/{referralId}/assignment`, `@AuditedAs(REFERRAL_ASSIGNED)`)
  takes a `Claimed` referral only (`Open` is 409 "Send this referral from the queue…"; others keep their 409), at any
  time, with **no cap, no window lock and its window kept**; it locks the referral, then the Master, restarts
  `assignedAt` and `remindersSent`, writes the "reassigned from … to …" note and a `SENT` row for the new Master only,
  and the same Master is a no-op. Responses carry `assignedMaster` (`{id, name}` only), `assignedAt`, the window and
  `directionDueBy` (computed at read time from the setting); `GET /caseworker/masters` answers `{masters}` only.
  **`unassignOverdue`** (was `reclaimStaleClaims`) releases a `Claimed` referral whose `coalesce("assignedAt",
  "claimedAt")` is older than `processingWindow()` by one conditional `UPDATE` re-checking state and cutoff, clearing
  the claim and all four assignment columns (V43's checks require it), back to the queue with one "returned to the
  queue to be sent again: no direction from {name} within 7 days" note; `touch` changes only `lastTouchedAt` and
  extends nothing. It runs at the judicial request-time triggers and on `ReferralUnassignment`'s timer
  (`REFERRAL_UNASSIGN_ENABLED`, default true; `REFERRAL_UNASSIGN_INTERVAL`, `PT15M`), which refuses a caller
  transaction and never throws (one WARN, the exception class only). A pre-V43 claim keeps its subject and no Master,
  stays visible to its claimer, and `MasterService.linkIfListed` attaches it (`attachLegacyClaims`) and gives a newly
  linked Master the referrals sent while unlinked (`attachToLinkedMaster`), in the link's transaction. Prod starts on
  F1, so nothing was migrated. See `docs/plans/completed/20261030-f1-referral-queue-and-batch-send.md`.
- **The Masters list is the Delivery Manager's, and a Master is linked by email, once.** `deedpoll_master` (V42)
  holds a name, a lower-cased unique email and an available flag; there is no delete, because referrals and history
  refer to a Master, so one who leaves is made unavailable. `config/MasterLinking`, a `HandlerInterceptor` on
  `/judicial/**` (not `JudicialReferralService.visible`, which the judicial lists and document routes do not share),
  calls `MasterService.linkIfListed` on every judicial request: a `Role.JUDICIAL` caller with a subject and an IDAM
  email (`CurrentUser.email`, userinfo's `email`, else its `sub`, which is where HMCTS IDAM puts the address) links an **unlinked** entry with that email by one conditional `UPDATE
  … WHERE idam_subject IS NULL`, so racing pods link once, and records `MASTER_LINKED` with the system actor (adds and
  edits are `MASTER_ADDED`/`MASTER_CHANGED`, field names only, an unlinking email change naming `linked`). Linking
  never creates an entry, never relinks one held by another subject (a fixed WARN naming nobody), and is best effort:
  a failure is a WARN with the exception class only and the request proceeds. Changing a linked Master's email unlinks
  it, so the new address must sign in to link again. **The subject is never published** (`Master` has no component
  for it) and **the caller's email is never logged, audited, noted or put in an error**: a duplicate is a 409 naming
  the `email` field in words that do not echo the address, including when a race reaches the unique index.
- **Bank holidays are a list, not a fetch.** `deedpoll_bank_holiday` (V42) is seeded with GOV.UK's England and Wales
  dates for 2026–2028 as literals; nothing calls the internet. `BankHolidays.isWorkingDay` is Monday to Friday and
  not listed, with no capability check and no cache, and never reads the table for a weekend. A Delivery Manager adds
  (409 on a listed date) and removes (404 on an unlisted one) under `MANAGE_PROCESS_CONFIG`, audited as
  `BANK_HOLIDAY_ADDED`/`_REMOVED` with field names only. Dates beyond 2028 must be added by a Delivery Manager or a
  later migration before the referral windows reach them.
- **The Master emails have their own ledger, not the case outbox.** F1's sent email (`SENT`, one per Master per
  batch send, keyed `send:{uuid}` with one UUID per request, so a replay writes none and two sends are two emails; and
  one to the new Master on a reassignment, keyed `{referralId}@{assignedAt}`) and D3's reminder (`MasterReminders`,
  working days 07:00 to before 18:00 `Europe/London`, one email per Master counting every undirected referral) write
  `deedpoll_master_email` (V44, V45, V46), because `deedpoll_notification` is case-scoped and these span cases. **V44's
  `period_key` is `varchar(64)`**; `MasterEmailPeriodKeysTest` pins both keys under it. The ledger copies the outbox's
  rules, not its tables: `unique (master_id, kind, period_key)` makes pods enqueue once; a `SENT` row commits in the
  send's or reassignment's own transaction (`MasterEmailTransactions.enqueueSent`/`enqueueReassigned`, `MANDATORY`)
  and a reminder's `"remindersSent"` claims in the same transaction as its rows; the drain timer sends them, never the
  request. `MasterEmailTransactions` commits `Sending` with `send_started_at` before `MasterEmailSender`'s one
  Notify call (the only Notify caller outside the case outbox and Gazette, kept in `notify/` by
  `NotificationSecurityTest`); only a `TEMPORARY` refusal returns to `Pending`, eight attempts with the outbox's
  backoff; an unknown outcome or an expired `Sending` lease is `Failed` and **never resent** (ADR-0007). A send, a
  reassignment or a withdrawn direction resets `"remindersSent"` to 0; a new path that restarts the clock must too.
  Both kinds' personalisation is `master_name`, `referral_count`, `my_referrals_link`
  (`{ADMIN_BASE_URL}/judicial/referrals/mine`; A-1: no per-referral list), and the Delivery Manager's
  `processing_window` and `reminder_interval` in words, read at send time (Steve, 2026-11-02: a template must not state
  a setting as fixed text, and must use only these five names). **The window digest is gone**:
  `MasterEmailKind.DIGEST` stays only because AAT's ledger holds `DIGEST` rows; it is `retired()`, has no template key,
  never reads as provisioned, and a leftover `Pending` one is settled `Skipped`. `deedpoll_window_digest_run` is left
  as history. **Unprovisioned is a visible skip:** with `master-referral-sent`/`-reminder` on `DEED_POLL_PLACEHOLDER`
  (the chart's value everywhere until the templates exist) rows are written `Skipped`, so provisioning later never
  sends a backlog. A provisioned template with no `ADMIN_BASE_URL` fails start-up. The ledger holds the Master's id,
  never the address, which is read from the Masters list at send time and never logged. The frozen referral list is
  re-read at send time too, counting only those still `Claimed` by that Master with no decision; none left is
  `Skipped`. The templates are not `EmailTemplate` members (`MasterEmailKind` carries their keys). See
  `docs/MASTER-EMAILS.md`.
- **Management information is aggregate-only, and its periods are computed twice.** `ManagementInformationService.admit`
  checks `VIEW_MANAGEMENT_INFORMATION` before `MiParameters.parse`, so a 403 never depends on the parameters. The SQL in
  `repository/ManagementInformationRepository` is constant, binding `MiGranularity.field()` as `date_trunc`'s field,
  and each operation reads in one read-only repeatable-read transaction, bounded first by `MiStatementTimeout`
  (transaction-local, as the case list's; there is no rate limit on these reads, so never remove it). K2's decision is
  the latest decided referral **on or after `dateReferred`**, falling back to `masterDateOfDecision` only when the case
  has no decided referral at all: a re-referred case keeps its earlier decision, and pairing that with the new
  `dateReferred` would report a pending referral as a negative interval. `MiGranularity.start`/`next` repeat that
  truncation in Java so empty periods are still reported, and the service joins the database's rows to the Java
  periods by start date: **if the two disagree, every period reads as zeros and nothing fails**, so change both
  together with a period-edge test. No response may name a case or referral; the controller test refuses schema
  properties that look like ids, references, names or text, which is why there is no read audit (decision D5 of
  `docs/plans/completed/20261103-mi-dashboard.md`).
  **One internal aggregate reaches citizens, and it publishes no count** (plan 20261214-citizen-4a).
  `domain/mi/StageTimings` gives each K2 interval's median over intervals that ended in the last 90 days, from a query
  that shares the `spans` SQL with `STAGE_DURATIONS` (one constant, so the two cannot drift). It has no endpoint, and
  only the citizen dashboard's `next_step` (`CitizenNextSteps`) reads it. The count is the court's throughput, so it
  only gates the figure (`CITIZEN_TIMING_MIN_INTERVALS`, default 20) and never reaches a DTO. It is cached for an hour
  per pod, and a failure is cached for a minute and never thrown. The staff figures are unchanged by it. See
  `docs/CITIZEN-DASHBOARD.md`.
- **Ownership is the token's IDAM subject, never a display name.** `claimedById`/`decidedById` (V14) are what
  `claim`, `requireHeldBy`, `visibleTo` and the personal list compare; `claimedBy`/`decidedBy` are attribution
  only, and neither id is published in a DTO, a note or a log. A null owner id belongs to nobody — no fallback
  to the name, or a namesake regains access exactly where identity is uncertain.
- **A case column that mirrors the referral table is recomputed from truth, never pushed.**
  `currentReferralState` (V9), `awaitingConfirmationSince` (V17) and `publicationChangesDirected` (V54: true when the latest
  directed live referral asked for changes to the standard Gazette publication, `PublicationDirection`; published on
  every case summary, detail and saved-case response, informs the Gazette reviewer and gates nothing) are read-models on `deedpoll_deedpoll`,
  because the case list can only filter, sort and render columns of that one entity. Every write that could
  change the answer calls the single recompute — `ReferralService.refreshCurrentReferralState` /
  `refreshAwaitingConfirmation`, the second public only because `CaseEmailService.send` is in another package —
  inside the same transaction. The rule itself lives in a class with no database in it (`CurrentReferralState`,
  `ConfirmationWait`), so it can be tested independently of persistence. **A new write path that skips the recompute
  leaves the column wrong for ever and no existing test fails.**
- **A send's identity is the caller's `Idempotency-Key`, and it is transport rather than correspondence.**
  `POST /caseworker/cases/{id}/emails/{template}` requires the header — one compose journey mints one UUID and
  reuses it for every retry of that POST, a later journey mints another — and it is stored as
  `Notification.requestId`: NOT NULL, bound explicitly by `enqueue`, with V19's `gen_random_uuid()` default there
  only to carry a pre-V19 instance through a rolling deployment and deliberately **no `@PrePersist` fallback**,
  because a writer that cannot say which request it is should fail rather than invent one. It is the only *required*
  header bound anywhere in the service, which is why `DomainErrorHandler.missingHeader` handles
  `MissingRequestHeaderException` and not its parent. (The application deletion POST also takes an `Idempotency-Key`,
  bound optional and refused in the body's own words; see `docs/APPLICATION-DELETION.md`.) The id is published
  nowhere — no DTO, no note, no log line — asserted by an ArchUnit `noFields()` rule plus its counterpart that the
  column does exist on the entity; the rule exempts exactly `DeletionAdmissionResponse`, `DeletionRequestResponse`,
  `DocumentDeletionAdmissionResponse` and `DocumentDeletionRequestResponse`, whose `requestId` is the application or
  document deletion request's own resource id, not an email's key. Every
  lookup is case-scoped (`findByDeedPollIdAndRequestId`): widening it to the request id alone would answer one
  caller with another case's receipt.
- **A new email template is declared in a handful of places, and two of them fail silently.** The `EmailTemplate`
  member (key, display name, `EmailExclusionGroup`, `invitesReply`, resolved keys, slots, **document keys**), a
  personalisation record, four `switch` *expressions* in `CaseEmailService` — `cause`, `compose`,
  `reasonNotApplicable`, `startsConfirmationClock` — and a fifth in `FormsForCompletion.deedOf`, which is the only
  place an `EmailTemplate` meets a `DeedTemplate`. None has a `default`, so all five refuse to compile until
  somebody says what the new template's rule is. What fails silently is a missing `notify.templates.<key>` in
  `application.yaml` or a missing env var in the chart — the template then reads unprovisioned and never sends;
  `EmailTemplateTest.Configuration` now holds the enum's keys against `application.yaml`'s text so the first of
  those fails a test. A template that carries a document has a third such setting, `notify.document-retention-weeks`:
  `isProvisioned` asks three questions (template id, reply-to if `invitesReply`, retention if it carries a
  document), and a retention that is unset or outside the 1–78 weeks Notify accepts reads as unconfigured, so the
  drain refuses the send. The upper bound is in `NotifyProperties.retention` and not left to Notify because the
  client checks only the 2 MB size locally: a chart value of 104 would read as provisioned, the case's deed would be
  generated and stored, and only then would the drain take a 400 it classifies `PERMANENT`. A
  template is either **referral-driven or case-driven** and `EmailCause` says which — a case-driven one stores a
  null `referralId` and sits outside V15's partial index, so its only database protection is V20's key, and only
  if its group is one `exclusivePerCase()` names; otherwise the request id is all there is. A required `EmailSlot`
  carries the refusal sentence itself (`requiredBecause`) rather than a boolean
  plus a message, and `OpenAPIWriteBodies` renders that same sentence, so the document and the refusal cannot
  drift. Slot defaults come from `EmailSlots.defaults` and never from `parse` of an empty payload: a slot that is
  required and pre-populated from nothing would otherwise make `GET /caseworker/cases/{id}/emails` answer 400 for
  every case the template exists for.
- **A document reaches an applicant as a Notify download link, resolved at drain time and never stored.**
  `DocumentUploads` swaps the supporting-document ids the caseworker's send froze for `prepareUpload` tokens in a
  *copy* of the personalisation: a token expires and would be at rest in the database, so the row is read and
  never rewritten. The ids it resolves come from `EmailTemplate.documentKeys()` rather than from the map — an
  arbitrary personalisation value is not a document id — and they are read only through the case-scoped
  internal `CorrespondenceDocumentReader`, because the value came out of a stored `jsonb` column and would otherwise be
  a way to make one applicant's email carry another's deed. `confirm_email_before_download` is always true. **No
  failure here is `PERMANENT`** except an unconfigured retention, because `PERMANENT` is the one verdict whose row
  can be replaced and a replaced forms email is a second deed for one change of name. The rest divides on whether
  another attempt could answer differently, and `TECHNICAL` is **not** the retryable one — only `TEMPORARY` is. A
  document that could not be *read* is therefore `TEMPORARY`: `TECHNICAL` would fail the row on its first attempt,
  and a terminally failed row still occupies V15's and V20's indexes, so `resolveRefusedInsert` answers the
  caseworker's re-send with an idempotent 200 on a dead row and one unmounted volume costs a case its deed for ever.
  Retrying is safe because every read happens *before* `sendEmail`, and an exhausted retry lands on `Failed` with a
  `TEMPORARY` verdict, which those indexes count exactly as they counted a `TECHNICAL` one. What stays `TECHNICAL`
  is what no attempt fixes: a personalisation with no id for a key its template declares, a document over 2 MB, a
  client refusing one for an unenumerated reason.
- **A new case column has to be declared in four places**, or the build fails somewhere that does not name the
  cause: a reader in `DeedPollFields` (readable / writable / queryable are three separate decisions — `CaseSort`
  admits only readable names and `CaseQuery` only queryable ones), both `CaseDetailResponse` and
  `SavedCaseResponse`, and the shared `CaseResponseFields` test fixture. `DeedPollColumnsTest` checks the reverse: every
  stored column has a reader or a written-down exemption, which is where a column that must never be published
  (`ccdCaseReference`) goes.
  The case detail's `lastChangedOn` is not a column: it is derived (`repository/CaseLastChanged`, the later of
  `modifiedOn` and the case's newest audited non-read write), detail-only by design, and what application deletion's
  `STALE_CONFIRMATION` compares, so a child write path that records no `AuditTrail` event on its case lets a deletion
  through over a change nobody reviewed. It is a time, not a version: a child write in flight across the review or
  admission can slip past it, which is accepted because a deletion can be restored during its grace period
  (`docs/APPLICATION-DELETION.md`, *The stale check's window*). Never reintroduce a commit-time trigger that locks the
  case row to close that window: one was built and deadlocked against Gazette settlement and the referral queue.
- **A controller test must boot the whole context.** A `@WebMvcTest` slice does not get
  `SecurityConfiguration` — its include list covers `SecurityFilterChain` beans, and a
  `@Configuration` that merely *declares* one is not itself one — so a slice asserts Boot's defaults
  in both directions: it refuses a public path and admits a protected one under `@WithMockUser`.

## Build and test

```bash
./gradlew build                            # compile + checkstyle + unit tests + integration
./gradlew test --tests "*Conformance*"     # the port against the vendored specification
./gradlew test --tests "*Security*"        # authentication and namespace separation
./gradlew integration                      # the integration source set alone
./gradlew generateCCDConfig                # the CCD definition, under SPRING_PROFILES_ACTIVE=config-gen
./gradlew cftlibTest                       # the in-process CCD stack, end to end — local only, not in build
```

`build.gradle` pins a **Java 21** toolchain; an older JDK fails before compiling. `-Werror` is on.

On this machine, export `TESTCONTAINERS_RYUK_DISABLED=true` — Ryuk listens on IPv6 inside its
container and this Docker configuration does not forward that. `ContainerDatabase` already reaches
containers over the Docker bridge network in preference to a published port, for the same reason.
`failFast` is set on `integration` but deliberately **not** on `test`, so a unit run reports every
failure rather than only the first.
