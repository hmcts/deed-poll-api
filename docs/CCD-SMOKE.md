# CCD foundation — the operator-run AAT smoke procedure

Written 2026-09-27 by plan 02's Task 9, and step 3 rewritten the same day by plan 02b's Task 6.

**Steps 1–3 were run in AAT on 2026-10-16, and answered as written** once three fixes landed (see "AAT run, 2026-10-16"
below). Before that date this was a procedure, not evidence; it still is for every other environment, and none of
it can run anywhere until every item in [plan 02's Dependencies](plans/completed/deed-poll-api-02-ccd-foundation.md#dependencies--outside-this-plan-and-not-ralphex-work)
is done there. What *has* been proved is the code, against WireMock and against the in-process cftlib stack
(`./gradlew cftlibTest`, `CcdLinkingCftlibTest`), on placeholder identifiers throughout.

Run it by hand, in order, and stop at the first step that does not answer as written. Every step names what it
expects; a different answer is a finding, not something to work around.

## 0. What has to exist first

Each of these is onboarding and belongs to Steve; the plan's Dependencies section is the list of record.

| Input | Where it lands in this service |
|---|---|
| Confirmed jurisdiction and case type id | `CCD_JURISDICTION_ID`, `CCD_CASE_TYPE_ID` (default `DEED_POLL_PLACEHOLDER`) |
| The IDAM role the system user holds | `CCD_SYSTEM_ROLE` (default `DEED_POLL_PLACEHOLDER`) — mapped onto the `DEED_POLL_SYSTEM` access profile |
| The system user and its password | `DEED_POLL_SYSTEM_USERNAME`, `DEED_POLL_SYSTEM_PASSWORD` (empty by default; `SystemUserTokens` refuses an empty one) |
| IDAM's API, for the password grant | `IDAM_API_URL` (default `http://localhost:5000`), set alongside `IDAM_API_ISSUER_URL` |
| An IDAM OAuth client for the password grant | `IDAM_CLIENT_ID`, `IDAM_CLIENT_SECRET`, `IDAM_CLIENT_REDIRECT_URI` |
| `deed_poll_api` registered with S2S, secret in `deed-poll-aat` | `DEED_POLL_API_S2S_SECRET` |
| Data-store's URL in the environment | `CCD_DATA_STORE_URL` (default is a local stack's 4452) |
| The linking operation's timings, if the defaults do not suit | `CCD_LINKING_LEASE` (`PT5M`), `CCD_LINKING_SETTLE_AFTER` (`PT10M`), `CCD_LINKING_MAX_ATTEMPTS` (`15`), `CCD_LINKING_RETRY_AFTER` (`PT5M`, times the tries so far), `CCD_LINKING_MAX_RETRY_AFTER` (`PT1H`, the longest one wait may be; 15 tries span about 8.5 hours: 5 + 10 + … + 55 minutes, then three hours), `CCD_LINKING_TIMER_INTERVAL` and `CCD_LINKING_TIMER_INITIAL_DELAY` (`PT1M` each); the claimant is `HOSTNAME` |
| The linking sweep, for all three triggers (case list, create, timer) | `CCD_LINKING_SWEEP_ENABLED` (`false`; set `true` only once everything above is in place), `CCD_LINKING_SWEEP_MAX_RECORDS` (`2`), `CCD_LINKING_SWEEP_MAX_RECONCILIATIONS` (`5`), `CCD_LINKING_SWEEP_MAX_DURATION` (`PT15S`) |
| Data-store routes our case type to us | data-store's `ccd.decentralised.case-type-service-urls`, keyed on a **prefix of the case type id** |
| `deed_poll_api` allowed to call data-store; `ccd_data` allowed to call us | data-store's S2S allowlist; ours is the constant `SecurityConfiguration.CCD_PERSISTENCE_CALLERS` |
| `deed_poll_api` allowed to call definition store for controlled import | AAT `DEFINITION_STORE_S2S_AUTHORISED_SERVICES`; Flux #48117 supplies the missing caller entry |
| Roles/profiles registered in definition store | `deed-poll-system-update`, `DEED_POLL_SYSTEM`, `caseworker-deedpoll`, `caseworker-deedpoll-admin`, `caseworker-deedpoll-judicial`, `DEED_POLL_READER`, all at `PUBLIC` |
| The API accepts the system client's token audience | `IDAM_API_AUDIENCES` includes `deed-poll-api` alongside `deed-poll-admin` in AAT |
| The API accepts the system user's token issuer | `IDAM_API_ADDITIONAL_ISSUERS` lists AAT's ForgeRock issuer (flux `aat.yaml` only); without it every CCD link is a 401 |
| data-store → our `.internal` address reachable | network (`azure-platform-terraform#3161` created the address) |

Two things cftlib found that no WireMock test could have, both repeated here because both fail quietly:

- **The routing key is a prefix, and environment-variable binding eats underscores.** Spring reads every `_` in a
  variable name as a separator, so `CCD_DECENTRALISED_CASE-TYPE-SERVICE-URLS_DEED_POLL_X` binds as
  `deed.poll.x` and routes nothing. Use a prefix without underscores, or set the map in yaml.
- **Registering only the access profile is not enough.** Data-store takes a pseudo role assignment's security
  classification from definition store's user-role table keyed on the **IDAM role's** name. Without it, our
  `/ccd-persistence` commits the binding and data-store then fails its own response ("null
  SecurityClassification for role: …") — a 502 to us, and the attempt waits in `AwaitingConfirmation`.

## 1. Generate and import the definition

> **Outside AAT, the import is a Jenkins stage, not this hand-run procedure.** From 2026-10-21 the `ithc` branch
> build imports DEEDPOLL through cnp-jenkins-library's "High Level Data Setup" stage, as pcs-api does (see
> [the plan](plans/20261021-ccd-high-level-data-setup.md)). It authenticates with the platform's `ccd_gw` and
> `ccd_gateway`, plus our own `definition-importer-*` account. That isn't the "borrowed key" this section warns
> against, because the platform supplies it. The procedure below is how AAT was onboarded on 2026-10-16, and it stays
> the record for AAT until master builds take the import over.

### AAT import prerequisites and request sequence — checked 2026-10-08

The durable importer credentials already exist in `deed-poll-aat` as
`definition-importer-username` and `definition-importer-password`. Account/client provisioning still
depends on [IDAM #1023](https://github.com/hmcts/idam-access-config/pull/1023) (which replaced #1016)
being merged and synchronized. Authenticate through the dedicated `deed-poll-api`
OAuth client using `api-idam-client-secret`, with its registered redirect
`http://deed-poll-api-aat.service.core-compute-aat.internal/receiver` and scopes `openid profile roles`.
Use the importer credentials for administration, not the runtime system-user credentials.

Definition store requires both user and service authorization. Use deed-poll's own `deed_poll_api` S2S
identity, registered by [service-auth-provider-app #1140](https://github.com/hmcts/service-auth-provider-app/pull/1140)
(merged 2026-10-13; Flux #48113 was closed unmerged). Flux #48117, merged 2026-10-12, admits it to
definition store. The AAT definition-store endpoint is
`http://ccd-definition-store-api-aat.service.core-compute-aat.internal`. Do not borrow `ccd_admin`, PCS
or another service's S2S key to bypass an absent allowlist entry.

Keep credentials, OTPs and tokens in process memory. Do not put them in shell command arguments, traces,
logs, committed files or the handover. Record response status, expected role names, definition version,
artifact checksum and import job ID only. These requests are prepared, not evidence of execution:

| Order | Request | Required outcome |
|---|---|---|
| 1 | IDAM `POST /o/token`, password grant using the importer and `deed-poll-api` client | 200 with an access token; no automatic retry of failed credentials |
| 2 | IDAM `GET /o/userinfo`, using that bearer token | Roles include `ccd-admin` and `ccd-import`; do not record the account's personal fields |
| 3 | S2S `POST /lease` for `deed_poll_api` using a fresh OTP, then `GET /details` | Both 200; details returns `deed_poll_api` |
| 4 | Definition store `GET /api/user-roles/deed-poll-system-update,DEED_POLL_SYSTEM,caseworker-deedpoll,caseworker-deedpoll-admin,caseworker-deedpoll-judicial,caseworker-deedpoll-team-leader,caseworker-deedpoll-delivery-manager,DEED_POLL_READER` with `Authorization` and `ServiceAuthorization` | Determine which roles exist and confirm every existing entry is `PUBLIC` |
| 5 | For each missing role only, `POST /api/user-role` with `role` and `security_classification: PUBLIC`, using the same headers | 201; then GET again and verify all eight entries. On conflict, reread rather than overwriting; stop if an existing classification differs |
| 6 | `POST /import?reindex=false&deleteOldIndex=false`, multipart field `file`, both authorization headers, and a newly recorded UUID in `X-Import-Job-Id` | 201 plus the import job ID; then read the job and definition back |
| 7 | `GET /import-jobs/{id}` and `GET /api/data/case-type/DEEDPOLL` with both authorization headers | Job is `COMPLETED`; imported definition has the agreed jurisdiction, role mapping, events and fields |

Choose and record the import UUID **before** uploading. If the response times out or is lost, inspect
that same job and the definition before considering another upload. `PENDING` is not a reason to submit
again; `FAILED` requires investigation, and an immediate 404 does not prove a request cannot still arrive.
A 409 for the same job ID means to inspect that job, not switch IDs automatically. Avoid unreviewed
reindexing or index deletion during onboarding. A successful definition import does not enable the sweep.

Verified against AAT definition-store image commit `906c27b`: its security chain applies service
authorization, `/import` requires the `ccd-import` authority, and it supports `X-Import-Job-Id` plus the
job-status endpoint. Role creation uses POST so an existing classification is not silently changed by PUT.

### Generate the artifact

```bash
export CCD_CASE_TYPE_ID=DEEDPOLL CCD_JURISDICTION_ID=DEEDPOLL CCD_SYSTEM_ROLE=deed-poll-system-update
SPRING_PROFILES_ACTIVE=config-gen ./gradlew generateCCDConfig --rerun-tasks
ls build/definitions/"$CCD_CASE_TYPE_ID"
```

Expect one directory named for the case type. Its contents must match `src/test/resources/ccd-definition/` except
for the three identifiers — two states (`Registered`, and Retain and Dispose's `PendingDisposal`), four events
(`linkDeedPoll`, `updateSupportingDocuments` from `Registered`, and the SDK's `MarkForDisposal` and `ConfirmDisposal`,
both `TTLIncrement` 0) and four data fields (`deedPollId`, `deedPollReference`, `supportingDocuments` and the
platform `TTL`), plus the generated `caseHistory` presentation field.
`DEED_POLL_SYSTEM` retains its existing grants: CR on the linking event and its two fields, CRU on the case type,
`Registered` and the document event, and CRUD on `supportingDocuments` (D permits collection-item removal); plan
20261118 adds CRU on `PendingDisposal`, `TTL` and the two disposal events. `DEED_POLL_READER` has nothing on
`PendingDisposal`.
The role mapping must map `idam:deed-poll-system-update` to that profile. The three staff roles
`caseworker-deedpoll`, `caseworker-deedpoll-admin`, and `caseworker-deedpoll-judicial` map to
`DEED_POLL_READER`: R only on the case type, Registered state and supportingDocuments. No staff event,
mutation, history or identifier-field grants. Register all eight names (row 4) at PUBLIC before import: #100 added Team leader and Delivery Manager to the reader mappings.
Do not assign the system role/profile to staff. Ordinary caseworkers need the new product role assigned
in IDAM; a previously roleless account cannot pass CCD read checks. Refresh its login after assignment.

After import, use one user of each type to download the same synthetic attached document. Each must get
the expected bytes using their own bearer token. CCD event submission must refuse each staff user;
starting an existing-case event alone does not prove write authority. Confirm a user with no deed-poll
role cannot retrieve the binary, and a wrong case/document pair returns 404 without contacting CDAM.
This grants CCD document reads across DEEDPOLL, including judicial users; it adds no judicial download
route and does not change referral visibility or application editing rules.

Convert the JSON to a spreadsheet with CCD's definition processor, as `pcs-api`'s `bin/create-xlsx.sh` does
(`hmctsprod.azurecr.io/ccd/definition-processor:latest json2xlsx -D <dir> -o <file>.xlsx`), and import it through
whoever owns the import in AAT (a Dependencies item). Expect the import to be accepted. A refusal naming layouts
("At least one layout case field must be defined…") means the generated definition is not the one pinned in
`DeedPollDefinitionTest`.

## 2. Authentication with the provisioned identities

With the service deployed on the confirmed configuration:

1. **The system user signs in.** A password grant for `DEED_POLL_SYSTEM_USERNAME` against the configured client
   returns a token whose IDAM userinfo `roles` include `CCD_SYSTEM_ROLE`. If the role is absent, stop: the persistence chain
   will refuse every callback.
2. **`/ccd-persistence/**` refuses everybody but data-store.** From inside the cluster:
   - no `ServiceAuthorization` → **401**;
   - a valid S2S token for `deed_poll_api` (our own name) → **403**;
   - a valid S2S token for any other service but `ccd_data` → **403**.

   Do not try the success path by minting a `ccd_data` token by hand; step 3 exercises it the way data-store does.
3. **Nothing else moved.** A caseworker call to `/caseworker/cases` still needs only the bearer token — no
   `ServiceAuthorization` — and `/callbacks/**` and `/noc/**` stay refused or unmapped.

## 3. Create and read one case

**Three triggers, one switch** (plans 02b and 20261201). Once `CCD_LINKING_SWEEP_ENABLED=true`,
`POST /caseworker/cases` links its new record before it answers (waiting at most `CCD_LINKING_ON_CREATE_MAX_WAIT`,
`PT5S`; a slower link carries on after the answer), every pod runs `CcdLinkingSweep` every
`CCD_LINKING_TIMER_INTERVAL` (`PT1M`, first run `CCD_LINKING_TIMER_INITIAL_DELAY` after start-up), and every
`GET /caseworker/cases` still runs it too. Switch it on only after steps 1 and 2 answered as written: with the sweep on
and onboarding incomplete, every attempt fails before submission, and every trigger drives the head of the queue
towards `NeedsRepair`, `CCD_LINKING_MAX_ATTEMPTS` tries at a time. Each sweep links at most
`CCD_LINKING_SWEEP_MAX_RECORDS` records, oldest first, so records that already existed are linked first. There is
still no HTTP endpoint that links a named record. No flux change is needed for the timer or the create: they follow
the switch each environment already sets.

**Through a CCD outage.** A refused try waits `CCD_LINKING_RETRY_AFTER` (`PT5M`) times its tries so far, never more than
`CCD_LINKING_MAX_RETRY_AFTER` (`PT1H`). With the default 15 tries that is 5 + 10 + … + 55 minutes (5.5 hours), then
three waits of an hour, about 8.5 hours of outage before an attempt is `NeedsRepair`. The sweep stops at its first
`RETRY_LATER`, so an outage spends one try per run on the head record only. Each move into `NeedsRepair` logs one WARN,
`CCD creation attempt {id} moved to NeedsRepair and needs an admin`, naming the attempt id and nothing else; alert on
that line.

With the sweep switched on, for one deed-poll record that has no CCD reference:

1. Create it with `POST /caseworker/cases` and expect it linked by the time the 201 arrives, or pick an existing
   unlinked record and wait for the timer (or request `GET /caseworker/cases`) until that record is at the head of
   the queue and linked. Expect the create's and the list's answers to be exactly what they would be with the sweep
   off. A failure is logged at WARN in fixed prose and never reaches the response.
2. Its creation attempt (`deedpoll_ccdcreationattempt`) is `Linked`, and `deedpoll_deedpoll."ccdCaseReference"`
   holds a 16-digit reference. As an admin, `GET /caseworker/ccd-attempts` shows the same thing without database
   access: the record no longer appears in the page, and the `Linked` count has grown by one.
3. Read `GET {data-store}/cases/{reference}` as the system user. Expect the same reference, the confirmed case type
   and jurisdiction, state `Registered`, `deedPollId` equal to the record's UUID and `deedPollReference` equal to
   its display reference.
4. Request the list again. Expect no second case in CCD: a linked record is never selected again.

An attempt left in `AwaitingConfirmation` is the operation doing its job: read its bounded failure detail, fix the
environment, and let later sweeps (the timer's or the list's) settle it. Each sweep reconciles at most
`CCD_LINKING_SWEEP_MAX_RECONCILIATIONS` expired claims and `AwaitingConfirmation` attempts. **It never reads
`NeedsRepair`.** A `NeedsRepair` attempt stays live and blocks a fresh creation for its record, but it no longer
blocks the queue. A released `Pending` attempt waits `CCD_LINKING_RETRY_AFTER` times its tries before the next one, never more than
`CCD_LINKING_MAX_RETRY_AFTER`.

### Repairing an attempt

These endpoints need a caseworker holding `caseworker-deedpoll-admin`. Anyone else gets a 403. Neither move calls
CCD or writes a binding. Each is one conditional statement from `NeedsRepair`, and the next sweep (the timer's or a list request's) does the
rest.

1. `GET /caseworker/ccd-attempts[?status=NeedsRepair&page=&size=]`. Expect the counts per status and a page of
   attempts that are not `Linked`, each with its bounded `failureDetail` and `canRetryFromScratch`. `status=Linked`
   is a 400.
2. Read the record and CCD before choosing a move:
   - `POST /caseworker/ccd-attempts/{attemptId}/reconciliation` (`NeedsRepair -> AwaitingConfirmation`) is always
     open. Use it once the environment is fixed, so that the next sweep reads the binding and CCD again.
   - `POST /caseworker/ccd-attempts/{attemptId}/retry` (`NeedsRepair -> Pending`, tries reset) is open only while
     `canRetryFromScratch` is true. That means either nothing was ever submitted to CCD for this attempt, or every
     try was refused with nothing bound (its `failureDetail` ends `no attempts left`). Otherwise it is a 409 that
     says so. Use reconciliation instead.
   - **An attempt that ran out of tries on refused submissions is retryable** (V24, 2026-09-28). Fix the cause of
     the refusals first, or the retry spends its tries the same way. Reconciling it first does not close the retry.
     After a retry, a submission whose outcome is unknown makes the attempt non-retryable again, and that is
     deliberate.
3. Expect a 200 with the attempt as it now stands. An attempt that is not `NeedsRepair` is a 409, including the
   second of two admins acting at once. An unknown id is a 404. Every move, made or refused, is logged at INFO with
   the attempt id and without the admin's identity.

**Never clear a binding or delete an attempt to make a retry happen.** A fresh start-event token mints a fresh
idempotency key and can create a second case for one record. `retry` is safe only because it is refused whenever a
submission may have reached CCD.

## 4. Record the result

Write what ran, when, against which identifiers and with what answer into `docs/RESUME.md`. Only then does
"CCD works in AAT" become a statement anybody should repeat.

## AAT run, 2026-10-16

| Step | Answer |
|---|---|
| 1 | Importer password grant 200 with `ccd-admin`/`ccd-import`; S2S `deed_poll_api` 200; all eight roles absent, then registered at PUBLIC (201 ×8); import job `366dc535-f40b-4e3e-a8f3-feffa19aef87` COMPLETED with no warnings: `DEEDPOLL` v1, ACLs as above |
| 2 | System user holds `deed-poll-system-update`; `/ccd-persistence` 401 without S2S and 403 with our own; bearer-only caseworker call 200 |
| 3 | With the sweep on at `CCD_LINKING_SWEEP_MAX_RECORDS=1`, two list requests linked KBDP2026-00001 → `1792169527531407` and KBDP2026-00002 → `1792169662102725`, both `Registered` with `deedPollId` and `deedPollReference` set; no second case for either |

Three things stood between step 1 and step 3, each now fixed and each worth knowing in the next environment:

- **Password-grant tokens carry ForgeRock's internal issuer.** Step 2's bearer-only call was 401 "The iss claim is
  not valid" until #108 added `IDAM_API_ADDITIONAL_ISSUERS` and flux set it for AAT (cnp-flux-config#48329). Without
  it every link is a 401, because data-store forwards the system user's token to `/ccd-persistence`.
- **A chart `values.yaml` change without a `Chart.yaml` version bump never reaches a flux environment.** Flux's
  HelmChart reconciles on `ChartVersion`, so #109's new `ENVIRONMENT_NAME` stayed out of the pod, its guard refused to
  start, and AAT silently stayed on the previous image until #111 bumped the chart. Compare `GET /info`'s commit with
  the flux image tag when a deploy seems to have no effect.
- Sweep switch-on is cnp-flux-config#48332 (`CCD_LINKING_SWEEP_ENABLED=true`, `MAX_RECORDS=1`).

Traps when checking:

- **Data-store's legacy search (`GET /caseworkers/{uid}/jurisdictions/DEEDPOLL/case-types/DEEDPOLL/cases`) returns
  `[]` for decentralised cases**: their data lives in this service's database. Read by reference instead, with
  `GET /cases/{reference}`, `experimental: true` and `Accept: application/vnd.uk.gov.hmcts.ccd-data-store-api.case.v2+json`
  (anything else is a 406).
- **`ERROR ... MessagePublisher Case type DEEDPOLL is not known` on every event is not a failed link.** The SDK's
  `DefinitionRegistry` loads definitions only from the relative path `build/cftlib/definition-snapshots`, absent in a
  deployed image, so `MessagePublisher` skips publishing the event to `message_queue_candidates` and returns. Linking
  succeeds; no CCD case event is published. Nothing in deed poll consumes them today; anything that would (work
  allocation, for example) needs this resolved first.

**Linking runs oldest first, about 1.5 s per link in AAT** (as observed when it ran only inside the case-list
request). Since plan 20261201 a create links its own record, and every pod's timer runs the sweep each
`CCD_LINKING_TIMER_INTERVAL`, so throughput is about `CCD_LINKING_SWEEP_MAX_RECORDS` per pod per minute, bounded by
`CCD_LINKING_SWEEP_MAX_DURATION`, whether or not anybody opens the list. That keeps up with new records day to day,
but a large backlog — every historical record at production go-live — would still take hours to link and would hold
older unlinked records ahead of any the create could not link, and with CDAM on an unlinked record's uploads
are refused (409, case not ready). Production needs a planned backfill before CDAM is enabled; it is a release gate in
the documentation repo's deployment readiness checklist.
