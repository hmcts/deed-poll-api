# deed-poll-api

## Purpose

The backend service for deed poll case management. It serves the caseworker admin service and the
judiciary's own referral screens, and will later also serve the citizen-facing service — which is why
it has separate `/caseworker/**`, `/judicial/**` and `/citizen/**` namespaces, sharing no DTO between
them.

It is a port of the TypeScript domain layer in the sibling repo
[`hmcts/deed-poll-admin`](https://github.com/hmcts/deed-poll-admin) (`libs/deed-poll`), which is the
specification for this service. Build plans live under [`docs/plans/`](docs/plans).

## What's inside

Scaffolded from [`hmcts/spring-boot-template`](https://github.com/hmcts/spring-boot-template), so it
contains:
 * application skeleton
 * common plugins and libraries
 * [HMCTS Java plugin](https://github.com/hmcts/gradle-java-plugin)
 * docker setup
 * OpenAPI documentation (the template's publish to [hmcts/cnp-api-docs](https://github.com/hmcts/cnp-api-docs)
   is not wired up here — see "The OpenAPI document" below)
 * code quality tools already set up
 * MIT license and contribution information
 * Helm chart using chart-java.

The application exposes a health endpoint (http://localhost:4550/health) and a Prometheus metrics
endpoint (http://localhost:4550/prometheus). Those are the only actuator endpoints exposed —
`management.endpoints.web.exposure.include` lists `health, info, prometheus` and nothing else.

## The API surface

Thirty-five caseworker operations across twenty-two paths, plus eight judicial ones on a namespace of their
own (below), three privileged CCD-attempt ones (see [Repairing attempts](#repairing-attempts)), twelve
Gazette operations (Team leader or Delivery Manager, the resend included) (see [Gazette publication foundation](#gazette-publication-foundation)),
two Delivery Manager-only process-settings operations, three Masters-list and three bank-holiday operations whose
reads any staff role may call and whose writes need `MANAGE_PROCESS_CONFIG` (see [Process settings](#process-settings)),
two referral-queue operations that need `ALLOCATE_REFERRALS` (see [The referral queue](#the-referral-queue)),
four management-information reads that need `VIEW_MANAGEMENT_INFORMATION` (see
[Management information](#management-information)),
three Delivery Manager-only application-deletion operations that need `DELETE_APPLICATION` (see
[Deleting an application](#deleting-an-application)),
two document-deletion operations any staff role may call (see [Deleting a document](#deleting-a-document)),
twelve staff-guidance operations, four published-guide reads (two per surface) and eight that need `EDIT_GUIDANCE`
(see [Staff guidance](#staff-guidance)),
and two document previews, one per surface (see [Document previews](#document-previews)), counted apart.
`GET /me` (`getCallerAccess`) sits outside every namespace: any authenticated caller gets `staff`, `judicial` and
`capabilities` for themselves, `no-store`, with no identity, so the admin app renders what the api will enforce.
`/swagger-ui.html` is the authority; this table is the map — and `OpenAPIPublisherTest` asserts each count,
so a route added without a row here is a count that stops agreeing with the spec. `/me` and `/` are the only
documented paths outside the counted surfaces; `documentsNoUnlistedPath` allowlists them by name.

| Method | Path | What it does |
|---|---|---|
| GET | `/me` | The caller's own access: `staff` and `judicial` (does each area admit their roles) plus `capabilities` in `Capability` order. Any authenticated caller, `no-store`, no identity; a caller with no deed-poll role gets `false`, `false`, `[]` rather than 403 |
| GET | `/caseworker/cases` | The case list — a `filter` key (one of seven tabs), `where` conditions, a `q` search term, `sort`, `page` and `size`. The default order is newest first except `awaitingConfirmation` (longest wait first) and `readyForPublication` (oldest enrolment first) |
| GET | `/caseworker/cases/field-rules` | Show / hide / mandate rules for a `type`, `migrated` and `publishToGazette` |
| GET | `/caseworker/cases/{id}` | One case **with** its notes, witnesses and documents — one call, not four; its required `readOnlyFields` always holds `citizenConsiderations` and `citizenConsiderationDetails`, and also `feeReference` on an online application |
| GET | `/caseworker/document-types` | Every supporting-document type, with its applicability arrays |
| POST | `/caseworker/cases` | Create a case, allocating its reference number; a body naming `citizenConsiderations` or `citizenConsiderationDetails` is a 400 on that field; `returnReason`, `referralNotes` and `masterDirections` are capped at 2,000 characters, a CRLF or CR counting as one |
| PATCH | `/caseworker/cases/{id}` | Apply a patch — PATCH, not PUT, because the forms save one tab at a time; the same 2,000-character cap applies to a narrative field the patch carries. Naming `citizenConsiderations` or `citizenConsiderationDetails` is a 400 on every case, even null or unchanged. On an online application a different `feeReference`, null included, is a 400 on `feeReference`; its stored value is no change (ADR-0015) |
| GET | `/caseworker/cases/{id}/notes` | A case's notes |
| POST | `/caseworker/cases/{id}/notes` | Add a note |
| GET | `/caseworker/cases/{id}/notes/{noteId}` | One note |
| PATCH | `/caseworker/cases/{id}/notes/{noteId}` | Amend a note |
| DELETE | `/caseworker/cases/{id}/notes/{noteId}` | Delete a note — 204, and 404 through the wrong case |
| GET | `/caseworker/cases/{id}/witnesses` | A case's witnesses and declarants, oldest first |
| POST | `/caseworker/cases/{id}/witnesses` | Add a witness — all four fields required; name, address and occupation are trimmed, and a blank one is a 400 |
| GET | `/caseworker/cases/{id}/witnesses/{witnessId}` | One witness |
| PATCH | `/caseworker/cases/{id}/witnesses/{witnessId}` | Amend a witness — an omitted field is left alone; a present text field is trimmed and must not be blank |
| DELETE | `/caseworker/cases/{id}/witnesses/{witnessId}` | Delete a witness — **Team leader or Delivery Manager (legacy admin temporarily)**, 204, and 404 through the wrong case |
| POST | `/caseworker/cases/{id}/documents` | Upload a file (multipart) and record its document row |
| GET | `/caseworker/cases/{id}/documents/{documentId}/file` | Stream a document's stored file back |
| GET | `/caseworker/cases/{id}/documents/{documentId}/preview` | A read-only PDF rendition of it for the admin viewer — counted apart; see [Document previews](#document-previews) |
| GET | `/caseworker/saved-queries` | The shared library plus the caller's own, each flagged `selected` and `editable` |
| POST | `/caseworker/saved-queries` | Save a query — `name` required, unshared unless `shared` says otherwise, and **only a Team leader, Delivery Manager or temporary legacy admin may set `shared`** (403 otherwise) |
| GET | `/caseworker/saved-queries/{id}` | One saved query, if it is shared or theirs |
| PATCH | `/caseworker/saved-queries/{id}` | Amend one — the owner, or an **privileged query manager** if it is shared. Setting `shared` true needs MANAGE_SHARED_QUERIES; clearing it does not |
| DELETE | `/caseworker/saved-queries/{id}` | Delete one — same rule, 204, and its subscribers' selections cascade |
| PUT | `/caseworker/saved-queries/{id}/selection` | Add it to the caller's own list — 204, idempotent, no edit rights needed |
| DELETE | `/caseworker/saved-queries/{id}/selection` | Remove it from the caller's own list — 204 whether or not it was in it |
| GET | `/caseworker/cases/{id}/referrals` | A case's referrals to the judiciary, newest first — the history and the live one |
| POST | `/caseworker/cases/{id}/referrals` | Raise one — at least one reason, and **409** if the case already has one that is not closed or withdrawn. It is always `Open`, waiting in the [referral queue](#the-referral-queue) to be sent; a `masterId` is ignored as any unknown key is |
| GET | `/caseworker/cases/{id}/referrals/{referralId}` | One referral, with `assignedMaster` (`{id, name}`), `assignedAt`, `windowDate`, `windowSlot` and `directionDueBy` |
| PUT | `/caseworker/cases/{id}/referrals/{referralId}/assignment` | Reassign a `Claimed` referral to another Master (`masterId`) — **`ALLOCATE_REFERRALS`**, 403 before any field of the body is read. At any time, with no cap, keeping its window; `assignedAt` and its reminders restart and the new Master gets a sent email. **400** on `masterId` if the Master is unknown or unavailable, **409** for an `Open` referral ("Send this referral from the queue…") or any other state; the Master it already has is a no-op |
| POST | `/caseworker/cases/{id}/referrals/{referralId}/withdrawal` | Withdraw one — a transition to `Withdrawn`, and **409** if it is already terminal |
| POST | `/caseworker/cases/{id}/referrals/{referralId}/closure` | Close one whose direction has been actioned — a transition to `Closed`, and **409** unless it is `Decided` |
| POST | `/caseworker/cases/{id}/referrals/{referralId}/confirmation` | Record the applicant's answer to the *Request confirmation to proceed* email — `outcome` (`Confirmed` or `Withdrawn`) and an optional `note`. **409** if an answer is already stored (naming it and its date) and **409** if nobody asked this referral to confirm |
| GET | `/caseworker/cases/{id}/emails` | The Email tab in one call — which templates apply and why not, what has already been sent, and the slot defaults |
| POST | `/caseworker/cases/{id}/emails/{template}/preview` | What Notify would render for this case and these slots — writes nothing |
| POST | `/caseworker/cases/{id}/emails/{template}` | Enqueue one — an outbox row and a case note in one local transaction after any CDAM deed preparation. Requires an **`Idempotency-Key`** UUID header; a repeat of one key answers **200** with `enqueued: false`, the same key used for different content is a **409**, and so is the email of the group that contradicts one already asked for |

There are deliberately **no** case `DELETE` route, no document-type *endpoint* and no `validate` endpoint. A case
is removed only by a Delivery Manager's deletion request (see *Deleting an application*), never by a short-form
delete; `DeedPollService.removeDeedPoll` has no production caller. The one
writer of document types is `DeedDocumentService`, which creates the LOC020 and LOC022 rows the first time each
deed is generated because no migration seeds them — so `GET /caseworker/document-types` can grow by two without
anybody calling the API. The domain
implements and tests them; nothing consumes them, and the sibling prototype's mistake was building an API
for an imagined consumer. There is also no *duplicate* endpoint for a saved query: a client reads one and posts
a new one with a new name, and there is no server-side invariant an endpoint would protect.

The seven saved-query routes were the nineteenth to twenty-fifth, and they are the first resource here that is
**not nested under a case** — a saved query is a way of finding cases rather than a thing belonging to one. The
notes and witnesses routes get their scoping from the parent id in the path; this one has to get it from the
entity, which is why its permission rules are written out rather than implied:

- A query is **visible** if it is `shared` or the caller owns it. One that is neither is **404**, carrying the
  message an id that never existed gets, so no id is discoverable by watching status codes. That includes an
  privileged query manager naming somebody else's unshared query: the override reaches shared queries only, and the
  visibility rule is what enforces that rather than a second check.
- A query the caller can see but may not change is **403**. They are already looking at it, so there is nothing
  left to conceal, and a 404 there would be a lie a client cannot act on.
- **Selection is a separate sub-resource** rather than a field on the query. Amending a query is the owner's
  right; choosing to see it is every caseworker's, and keeping them apart is what stops "add this to my list"
  needing edit permission. A saved query is a **live reference, not a copy** — subscribers read the owner's
  edits, because a shared definition each subscriber owns a diverging copy of is the spreadsheet this service
  replaces.

Sharing is a **library, not a push**: publishing a query makes it findable, and each caseworker chooses which
found queries appear in their own navigation. Sharing with a *named* colleague is deliberately absent — this
service has no user directory, and a query is already a URL, so pushing one at somebody is a link in Slack.

The seven referral routes replace a process that ran on email
and a Teams channel: caseworkers batched ten referrals to a Master twice a day and polled a shared mailbox for
the returned direction. A referral is a **row of its own**, not a field on the case — the ported `dateReferred`
/ `masterName` / `masterDecision` block on `deedpoll_deedpoll` held one referral per case, latest-wins, and it
stays as the historical snapshot while a case may now carry many referrals over its lifetime. Six rules are
worth knowing before calling them:

- **At most one live referral per case.** A second while one is still `Open`, `Claimed` or `Decided` is a
  **409**, not a 400: nothing about the payload is wrong, and the same request succeeds once the live one is
  closed or withdrawn.
- **Withdrawal is a transition, not a delete or an edit.** The row survives as `Withdrawn`, distinct from
  `Closed` — closed means a direction was actioned — and there is no in-place editing of an open referral, so
  amending one is withdrawing it and raising another. (A *direction* is different: the directing judge may
  revise or withdraw it until the office closes the referral, which sets `directionChangedAt`.)
- **Closing is only possible once a direction has come back.** `Decided → Closed`, and anything else is a
  **409** — closing an `Open` or `Claimed` referral would end it with no direction on it, and
  closing a `Withdrawn` one would relabel an abandoned referral as an actioned one. Closing clears nothing and
  writes nothing back to the case's flat `masterDecision` / `masterDirections` columns: those stay the
  pre-migration snapshot, and the live direction is on the referral.
- **The applicant's confirmation is recorded once and never overwritten.** A second answer is a **409** naming
  what is stored and its date; an answer on a referral nobody asked to confirm is a **409** in different words.
  Recording one moves no case date and adds no case state — the wait is surfaced beside the derived state, never
  inside it — so the caseworker then does whatever the process requires through the ordinary case edit.
  The other end of that rule is on the Email tab: once an answer is stored, *Request confirmation to proceed* is
  no longer offered for that referral and sending it is a **409**. Asking again would re-start a clock that
  nothing reads — the waiting list counts only referrals with no answer yet — so the applicant would have been
  chased with the case absent from the list of cases waiting, and the new reply could never be recorded.
- **No role gate on raising, reading, withdrawing, closing or confirming.** Any authenticated staff caller may raise, read, withdraw, close
  and record a confirmation: in the process this replaces, anybody who works a case can email a Master and action
  the reply, and anybody can read the applicant's reply out of the shared inbox. The
  judicial role is the one that is different — `Role.JUDICIAL`, which IDAM does not issue and only the off-by-default AM role source can grant — and it gates
  the two transitions that are not on this surface. Sending and reassigning are the exception: they need
  `ALLOCATE_REFERRALS` (a Team leader or Delivery Manager).
- **Sent from the queue, capped per window.** A referral is `Open` (waiting to be sent) until a Team leader or
  Delivery Manager sends it to a Master from the [referral queue](#the-referral-queue); `Claimed` then means *sent*.
  Sending happens only while a referral window is open, and at most `windowCap` referrals are sent in one window
  across every Master (see [Process settings](#process-settings)). A window's count is every referral sent in it
  except any since withdrawn: a withdrawal gives its place back, a direction or a reassignment does not. Reassignment moves a
  `Claimed` referral to another Master at any time, with no cap, keeping its window.

**Every successful referral transition writes exactly one case note**, attributed to whoever caused it, because
there is no timeline concept in this domain beyond the notes grid and the referral has to appear where
caseworkers already look: raise, withdraw, close, send ("sent to … by the office", one per referral in a send) and
reassign ("reassigned from … to …") to the caseworker, direction to the judge, and the processing-window sweep's
("returned to the queue to be sent again: no direction from … within 7 days") to the service account, because a
released assignment erases the fact it is about. Recording the
applicant's confirmation writes one too, although it moves no state — the answer is an event, and the grid is
the only place it would appear.

**A third email, and the first one the case rather than a referral entitles.** *Chase missing documents* is
offered while the case's derived state is `AwaitingFurtherDocs` — the state the cascade derives from
`awaitingFurtherDocsInfo`, and only while no later date has moved the case past it — and it is a **409** otherwise,
in words that name the date to record rather than a field to correct. It reads no referral at all, so its outbox
row carries no `referralId` and sits outside the exclusion-group key: **a second chase is legitimate** and
deliberately not refused, which is why the send carries an idempotency key rather than relying on a database
constraint. Its one slot, `documents_required`, is **required and pre-populated from nothing** — this service
cannot derive which documents are outstanding — so the compose form opens on an empty box and an empty body is a
400 naming the slot; it is capped at 4,000 characters. The email invites a reply, so it reads **unprovisioned**
unless both its template id and `NOTIFY_EMAIL_REPLY_TO_ID` are set.

**A fourth and fifth email send the applicant the deed to sign, and they are the first that carry a file.**
*Forms for completion* and *Forms for completion for a child* are offered while the case's `signatureRequestedDate`
is null **and** the case's type routes to that email's deed — `Adult` and `AdultTransgender` take LOC020,
`Minor` and `MinorTransgender` take LOC022, and `DeedOfRelinquishment` and an unknown or unset type are offered
neither, each with its own sentence. They carry one **optional** slot, `additional_notes` — the same box, and the
same 1,000-character cap, as the two referral-outcome emails — which opens empty and may be sent empty. The notes are
part of the frozen personalisation, so one `Idempotency-Key` reused with different notes is a **409**, and the
Notify template has to place `((additional_notes))`: Notify drops a key its template does not name, so without the
placeholder a caseworker's note never reaches the applicant. Sending
one deliberately does **not** set `signatureRequestedDate` — who should, and when, is a business question this
service does not answer.

They are **mutually exclusive per case** rather than per referral, which is V20's unique index: no judge is
involved, so the rows carry no `referralId` and V15's key never sees them, and the second email is a **409**
naming the first. That is the opposite of the chase, where a second reminder is legitimate. A case that already
holds one deed and is asked for the other is refused too, in the deed's own words rather than the email's — the
route is a case whose type was corrected after its first forms email failed permanently, and an applicant must
not be sent a child's covering letter carrying an adult's deed.

The deed reaches the applicant as a **GOV.UK Notify download link with a confirmation step**, not an attachment —
the deed carries their name, address and email, so a URL anybody holding it could fetch is the wrong default. The
five and four static forms the emails also name are attached to the **Notify template**, so this service neither
stores nor sends them. Notify's *preview* nonetheless demands a value for each attached file's placeholder, so a
preview it refuses for exactly that is retried once with a sentence saying where the link will go under each
missing key shaped like a file name (`AttachmentStandIns`). A key this service owns is never stood in for, so a
misspelt `((deed_document))` still fails the preview with a 502, and nothing stood in reaches a send. Both emails invite a reply, so each reads **unprovisioned** unless its template id,
`NOTIFY_EMAIL_REPLY_TO_ID` *and* `NOTIFY_DOCUMENT_RETENTION_WEEKS` are all set — the first emails to need three
settings, and the retention has no working default because how long an applicant has to print, gather two
witnesses and find a commissioner of oaths is not this service's number to guess. It has to be **1 to 78 weeks**,
the range Notify accepts; anything else reads as unset, because the client checks only the 2 MB size locally and
an out-of-range value would otherwise fail permanently at Notify after the deed had already been stored.

**The send requires an `Idempotency-Key`, and the client has to make it mean something.** One compose journey
mints one UUID and sends it with every retry of the final POST — a request that timed out, a double-click, a
resubmit after a validation failure — and a later journey mints another. That is what lets one case be chased
twice on purpose while a double-click still sends one email, and it is a **breaking change for any client that
predates it**: a POST with no header is a **400** naming `Idempotency-Key`, and so is one whose value is not a
UUID. A repeat of the same key for the same case and content answers **200 with `enqueued: false`** and the first
send's receipt; the same key for a different email — edited text, a corrected applicant address, another refusal —
is a **409** telling the caseworker to start the email again, because neither reading is safe. A fresh UUID per
request satisfies the schema and destroys the protection. Neither the availability `GET` nor the preview takes the
header; neither writes a row. The key is stored as `requestId` (V19, unique per `("deedPollId", "requestId")`, so
one client's chosen UUID can never reach another case) and is published nowhere — not in a DTO, a note or a log.
It is consulted only once the insert reaches the database, so a retry that arrives *after* the case has moved on
is refused on the new state rather than answered with the earlier receipt: nothing is sent twice, and the Emails
tab is where the send that did happen is visible.

**An email writes case notes on the same reasoning, and they are markers rather than the record.** Enqueuing one
writes *"&lt;Name&gt; email sent. See the Emails tab for its delivery status."* in the caseworker's own transaction, so
a refused or rolled-back send leaves none and an idempotent repeat send writes no second one. An email that
**terminally** fails — Notify refused it, or it was retryable and ran out of attempts — writes a second note
pointing at the tab for the reason; a transient failure that will be retried writes nothing, because a note per
attempt would bury the timeline. The Emails tab holds the content, recipient, personalisation, state and the
provider's reason, and the note deliberately repeats none of them: it names the tab in prose rather than linking
to it, because note text is escaped when rendered and nothing may parse it. The failure note is attributed to the
caseworker who sent the email rather than to the service account that drained it, so the send and its outcome read
as one story — which also means a note can appear on a case during somebody else's request, since the drain runs
after whichever send commits. A replacement send after a terminal failure therefore leaves three notes for what a
caseworker thinks of as one email; that is the timeline being honest, and notes are never revised.

**A sixth case-list tab, `awaitingConfirmation`.** Where a judge has refused a request not to publish, the office
emails the applicant to ask whether they still want the deed enrolled; until the reply is recorded the case is
waiting, and this tab is the list of them. It is the one tab whose criterion is **not a case state** — a waiting
case is in whatever state its dates make it, ordinarily `Returned`. It defaults to longest wait first, because
a waiting list in creation order buries the case most at risk of being forgotten. The `readyForPublication`
filter separately defaults to oldest enrolment first. A `sort` the caller names still wins. Each row carries
`daysAwaitingConfirmation`, which reads 0 on the day the email went out, and the case read carries `awaitingConfirmationSince`. That column is a **read-model**
recomputed from the referral table by the send and by the recording; it is readable and not writable, so no patch
can put a case into the waiting list or take it out without an answer.

**Recording a direction is the judge's half of the loop, and it has no route on this surface.** It is a transition
on `ReferralService` — role-gated to `Role.JUDICIAL` — exposed on the judicial namespace below rather than bolted
onto the caseworker one. An assigned referral with no direction within the processing window (seven days as V42
seeds it; see [Process settings](#process-settings)), counted from `assignedAt` (or `claimedAt` for a claim made
before V43), is returned to the queue: its Master, `assignedAt` and window are cleared and it is `Open` again,
waiting to be sent again. Opening it does not extend the window. `unassignOverdue` runs on loading either judicial
list and on `ReferralUnassignment`'s timer:

| Variable | Default | What it does |
|---|---|---|
| `REFERRAL_UNASSIGN_ENABLED` | `true` | Runs the processing-window timer (tests switch it off) |
| `REFERRAL_UNASSIGN_INTERVAL` | `PT15M` | Its fixed and initial delay, ISO-8601 |

### The referral queue

Referrals wait in a queue, across every case, until a Team leader or Delivery Manager sends them to Masters in a
referral window (plan F1). Both operations need `ALLOCATE_REFERRALS` and answer 403 before reading the parameters or
the body.

| Method | Path | What it does |
|---|---|---|
| GET | `/caseworker/referral-queue` (`listReferralQueue`) | `state=Open` (the default): the referrals waiting to be sent, urgent first, then the oldest raised, then id. `state=Claimed`: those sent and not yet directed, for reassigning, the oldest sent first. Any other state is a 400. `page` (1-based) and `size` (default 25, at most 100). `window` gives the window open now (`current`, null outside one), the one that opens `next`, the `cap`, how many were `sent` in the open window, and each available Master's `sentInWindow`: of those sent in the window, how many they hold now, so a reassigned referral counts under its new Master |
| POST | `/caseworker/referral-queue/sends` (`sendReferrals`) | `{allocations: [{referralId, masterId}]}`, 1–100 entries, no referral twice. All or nothing. **409** outside a window (naming when the next opens), on each referral that is not `Open`, and when the window's sent count plus these would pass `windowCap` (saying how many more fit); **400** on each unknown or unavailable Master. A referral already sent to the same Master in the same window is skipped, so a body sent again after a lost answer is a 200 that changes nothing |

Each referral sent is `Claimed` by its Master, starts the processing window, and gets a case note and a
`REFERRAL_SENT` audit event; each Master with a new referral gets one sent email. A send takes a lock on the window
before any row lock, so two senders cannot both take the last places. Windows are working days only (see
[Process settings](#process-settings)).

### Management information

Four read-only, aggregate-only reports for Team leaders and Delivery Managers (`VIEW_MANAGEMENT_INFORMATION`; anyone
else is 403 before a parameter is read), built from the case's own milestone dates so migrated cases count as new
ones do (plan [20261103-mi-dashboard](docs/plans/completed/20261103-mi-dashboard.md)). No response identifies a case or a
referral; percentages are left to the reader.

Every operation takes `from` and `to` (`yyyy-MM-dd`, both inclusive and required, `to` no earlier than `from` and
at most 2 years after it), `granularity` (`WEEK`, an ISO week from Monday; `MONTH`; `QUARTER`) and `includeMigrated`
(default `true`; `false` leaves migrated cases out and counts them under `excluded`). A bad or missing parameter is a
400 naming it. Every period of the range is reported in order, empty ones included, the first and last clipped to
the range. Days are calendar days, each date cast to a day before subtracting (23:00 to 09:00 the next day is 1).
Percentiles are Postgres `percentile_cont`, published however small `count` is, and null when it is 0. Each response
echoes the resolved `parameters` and an `excluded` block, so nothing is left out silently.

| Method | Path | What it counts |
|---|---|---|
| GET | `/caseworker/management-information/volume` (`getMiVolume`) | `received`: cases whose `dateReceived` falls in the period, by `type` (none counts as `Unknown`). `openAtEnd`: cases received by the period's end with neither `dateEnroled` nor `dateReturned` by then. `excluded.noDateReceived` (all time) |
| GET | `/caseworker/management-information/stage-durations` (`getMiStageDurations`) | `count`, `medianDays`, `p95Days` per interval, bucketed by the period its **end** falls in: received → ready for Master, ready → referred, referred → decision (the latest non-null `decisionDate` of the case's referrals, else the case's `masterDateOfDecision`), signature requested → received, signature received → enroled. An interval missing either end is not one; one ending before it starts is `excluded.negativeInterval` |
| GET | `/caseworker/management-information/referral-outcomes` (`getMiReferralOutcomes`) | `decisions`: referrals by `decisionDate`, Approved and Rejected, each with its urgent sub-count. `confirmations`: by `confirmationReceivedAt`, Confirmed and Withdrawn (the applicant's answer to the directions). A date with no decision or outcome is excluded and counted |
| GET | `/caseworker/management-information/completion` (`getMiCompletion`) | Per intake cohort (the period `dateReceived` falls in): `received`, `completed` (split `enroled`/`returned`), `stillOpen`, and `daysToCompletion` to the completion date. A case with both completion dates is `excluded.contradiction` and counted nowhere else; a completion before receipt counts as completed but not in the percentiles |

What they cannot tell you:

- **The dates as they stand now.** Staff can edit every milestone date, so a figure reflects today's values, not a
  history of when someone entered them. The audit trail cannot stand in: no action records a state change, and it
  holds nothing before V36 or for the Dataverse records.
- **No duration for Awaiting further documents.** `awaitingFurtherDocsInfo` says when documents were asked for, and
  nothing records when they arrived.
- **No referral withdrawals by staff.** No column dates one, and the decision (O4) was not to add one.
- **A recent cohort looks fast**, because its slow cases are still open; show `stillOpen` beside the percentiles.
- SLA compliance, escalations and re-submissions are not reported: nobody has defined them yet.

At ten times prod's expected volume (10,000 cases) each 2-year monthly request answers in under 40 ms on the test
Postgres, so the reports add no index.

### Master emails

Two emails go to Masters rather than applicants: a **sent** email, one per Master per batch send (and one to the new
Master on a reassignment), and a **reminder** every reminder interval from the send or reassignment (working days,
07:00 to before 18:00 `Europe/London`, one email per Master counting every referral still waiting for their
direction). Both carry `master_name`, `referral_count` and `my_referrals_link`
(`{ADMIN_BASE_URL}/judicial/referrals/mine`), not a list of referrals. They have their own ledger,
`deedpoll_master_email` (V44–V46), not the case outbox, and a row whose send may have started is never sent again.
The window digest is gone: AAT's existing `DIGEST` rows still read, and a leftover `Pending` one is settled
`Skipped`. Both templates ship as `DEED_POLL_PLACEHOLDER`; while one is unprovisioned its rows are written `Skipped`,
so provisioning it later sends no backlog.

| Variable | Default | What it does |
|---|---|---|
| `MASTER_EMAILS_ENABLED` | `true` | Runs the reminder and drain timers (tests switch it off) |
| `MASTER_REMINDER_INTERVAL_CHECK` | `PT15M` | How often the reminder job looks for reminders due |
| `MASTER_EMAIL_DRAIN_INTERVAL` | `PT1M` | How often the ledger's pending rows are sent |
| `NOTIFY_TEMPLATE_MASTER_REFERRAL_SENT` | `DEED_POLL_PLACEHOLDER` | The sent email's Notify template id |
| `NOTIFY_TEMPLATE_CITIZEN_CONFIRMATION` | `DEED_POLL_PLACEHOLDER` | The citizen submit confirmation's Notify template id; unprovisioned, the confirmation is skipped |
| `NOTIFY_TEMPLATE_MASTER_REFERRAL_REMINDER` | `DEED_POLL_PLACEHOLDER` | The reminder's Notify template id |
| `ADMIN_BASE_URL` | empty | The admin host the emails' My referrals link points at |

Start-up fails if either template is provisioned without `ADMIN_BASE_URL`. See
[docs/MASTER-EMAILS.md](docs/MASTER-EMAILS.md) for the wording, the ledger's states and investigating a `Failed` row.

### Staff guidance

Twelve operations across ten paths, counted apart as `GUIDANCE_PATHS` (plan 20261218-guidance-editing). The 20 guides
(job cards) admin used to ship as code are seeded by V70 as version 1 of each; Team leaders and Delivery Managers edit
them through a draft and publish it as the next version.

| Method | Path | What it does |
|---|---|---|
| GET | `/caseworker/guidance`, `/judicial/guidance` | Every published guide's `slug`, `title`, `summary`, `version` and `publishedAt`; anyone in the area |
| GET | `/caseworker/guidance/{slug}`, `/judicial/guidance/{slug}` | One published guide with its `blocks`; never a draft |
| GET | `/caseworker/guidance/library` | Every guide's published content and its draft or `null` (`EDIT_GUIDANCE`) |
| POST, PUT, DELETE | `/caseworker/guidance/{slug}/draft` | Start (a copy of published, 201), save whole (`revision` checked) and discard (`?revision=N`) |
| POST | `/caseworker/guidance/{slug}/draft/publish` | The draft at `revision` becomes version N+1; a draft equal to published is 400 |
| GET | `/caseworker/guidance/{slug}/versions`, `…/versions/{version}` | The versions newest first, and one version whole |
| POST | `/caseworker/guidance/{slug}/versions/{version}/restore` | Makes the draft a copy of that version; never publishes |

Responses carry names only, never a subject. See [docs/GUIDANCE.md](docs/GUIDANCE.md) for the content rules, the
clash check and admin's half.

### The judicial surface

**Eight operations, on a namespace of their own.** They are *not* part of the thirty-five above: a judge is not a
caseworker with fewer permissions, and `/judicial/**` has its own controllers and its own DTOs so that a
caseworker response — which carries every field a caseworker sees, the privacy fields included —
cannot be reused for the judiciary by accident. An ArchUnit rule asserts the separation in bytecode.

| Method | Path | What it does |
|---|---|---|
| GET | `/judicial/referrals` | **Deprecated**, for one release because today's admin calls it: always an empty page, because referrals are sent by the office |
| GET | `/judicial/referrals/mine` | This judge's own work — the referrals sent to them before their `Decided` ones, urgent first among the undirected, then the oldest sent (or last reassigned) first, paged the same ten at a time, each with `assignedAt` and `directionDueBy` |
| GET | `/judicial/referrals/{referralId}` | One referral and the narrow `JudicialApplicationView` of its application (the display reference, new and old names, type, nationality, parents on a minor's application, and readable documents; no case id, payment or refund data, office processing record, witnesses or case notes). Opening it records `CASE_VIEWED` |
| GET | `/judicial/referrals/{referralId}/documents/{documentId}/file` | Download one of the application's readable documents — the judge the referral is visible to may; nobody may for an `Open` one. Records `DOCUMENT_DOWNLOADED` and is served with the caseworker download's headers |
| GET | `/judicial/referrals/{referralId}/documents/{documentId}/preview` | A read-only PDF rendition of it, to whoever may download it — counted apart; see [Document previews](#document-previews) |
| POST | `/judicial/referrals/{referralId}/claim` | **Deprecated** for one release: there is no pool to claim from, because the office sends referrals |
| POST | `/judicial/referrals/{referralId}/direction` | Record a direction — `decision`, `changesToStandardPublication` (required when `Approved`; ignored and stored as null when `Rejected`), and `directionsText` (required when there are changes) |
| PUT | `/judicial/referrals/{referralId}/direction` | Revise the judge's own direction (the `POST`'s body) while the referral is `Decided` and not yet closed |
| POST | `/judicial/referrals/{referralId}/direction/withdraw` | Withdraw the judge's own direction, no body — the referral returns to `Claimed` by the same judge, who may direct again |

Every route requires `Role.JUDICIAL`, which **IDAM does not issue** (only the off-by-default AM role source can grant it), enforced in the domain rather than by a
route matcher — so the whole surface fails closed for every token in existence today. Five rules are the surface:

- **Keyed on the referral, never on the case.** There is no `{caseId}` in a judicial URL, because a judge does
  not browse cases and must not be able to name one; the service resolves the case *from* the referral. That
  inverts the caseworker surface's case-scoping rule, so the safety boundary **moves** rather than disappearing:
  where a caseworker read is scoped by its parent, a judicial read is scoped by visibility.
- **Visibility.** A referral is visible to a judge only if it is `Claimed`/`Decided` and it is theirs. There is no
  pool: an `Open` referral is waiting for the office and visible to no judge, and one assigned to a Master who has
  not yet signed in is visible to nobody until linking gives it to them. Anything else is **404**: withdrawn, closed, or another judge's, in the same words an id that
  never existed gets, so no referral id is discoverable and one judge cannot learn another holds a case. The only
  403 here is the role gate. A referral they can see but not act on is a **409** — claiming one somebody got to
  first, directing one they no longer hold — because by then they are looking at it.
- **Ownership is the token's IDAM subject, not a display name.** `claimedById` and `decidedById` are what the
  claim, the direction, the visibility rule and the personal list all compare — so two judges sharing a display
  name cannot reach each other's referrals, and a judge whose name changes keeps their own. The name columns
  remain, as the attribution staff read; they authorise nothing. Neither id is published in any DTO, note or log,
  and a pre-migration row whose owner id is null belongs to nobody: it is invisible and cannot be directed.
- **Four writes and no more.** Claim, direct, and the directing judge's own revise and withdraw. No editing case
  data, no notes, no raising or withdrawing referrals, and no closure: closing is the office's acknowledgement that
  the direction has been actioned. Revise and withdraw require `Decided` by the caller, checked under the row lock,
  so a close that commits first makes them a 404. Both set the never-cleared `directionChangedAt` (V38), which
  caseworkers see as a flag with a case note, and record `REFERRAL_DIRECTION_REVISED`/`_WITHDRAWN`. A withdrawn
  direction is a live assignment again: withdrawal restarts the processing window, and if no direction follows
  within it `unassignOverdue` returns it to the office. Claim and direct are the
  api-2 transitions, so nothing about a state change is decided on this surface.
- **The lists sweep before they read.** Loading either list runs `unassignOverdue` first, so an overdue
  assignment is off the Master's own list in the same request that observed it. Opening a referral records when it
  was last touched and extends nothing: the processing window runs from the assignment.

**"My referrals" is the visibility rule's own list, not a history.** It holds exactly the referrals a judge may
see because they own them — `Claimed` where it is assigned to them, `Decided` where they gave the direction — so
`Open` is the office's instead, and `Withdrawn` and `Closed` drop off because the office has taken the work
back or actioned it. The same predicate drives the list and the individual read, so a row it shows can never link
to a 404. Whose list it is comes only from the token: there is no `?owner=` or `?claimedBy=`, because a list keyed
on anything a caller sent would be the enumeration the 404s above exist to prevent. It carries referral fields
only, and it is the one page a Master finds their work on.

The judicial application view is **wide by the business's decision of 2026-10-19** (it replaced the 2026-09-17
minimum): details, contact details, representative, nationality, minor and parent details, privacy (read-only),
the previous system's referral fields, witnesses and readable documents. It excludes the case id and reference,
payment and refund data, and the office's processing record. The address lines, declaration multiselects,
`publishToLondonGazette`, `migratedRecord` and `retainPermanently` stay out until the business answers.
Any *addition* to that set is a legal and policy decision, not an engineering one.

The witness delete was the eighteenth, and is **the one witness route restricted by role**: the capability
historical matrix restricted "Delete witnesses" to Administrator, like deleting a note. Today
DELETE_WITNESS grants that privilege to Team leader, Delivery Manager and temporary legacy admin. The check lives in `WitnessService.removeWitness` rather than on the route, so it holds for every
future caller, and it **refuses before it resolves** — a caller without the role gets 403 whether or not
the witness exists, so the status code cannot be used to tell an existing witness from a missing one. The
delete is a hard one, on the notes precedent, and there is **no minimum number of witnesses** a case must
retain: no artefact states one, so an authorised caller may delete the last witness on a case. That is the one
decision here the business might want changed.

Before the route existed, `removeWitness` was an ungated two-argument method safe only because nothing
called it — the shape the note delete had before it was gated. Adding the route without the gate would have
reintroduced that, so the gate landed with it.

The witness create, read and edit were the fourteenth to seventeenth, and arrived the same way the note
delete did: `deed-poll-admin` renders a case's witnesses and had no way to record one, which was the only
place on this surface where data was readable and not writable. The business document gives Basic User
"Create, view and edit witness records", so the capability existed and the route did not.
`WitnessService` already had all five operations and their tests — the routes are the consumer it was
keeping itself for. Neither write is role-gated: the capability matrix marks "Add and edit witnesses" for
both roles.

The note delete was the thirteenth, added 2026-09-08 on exactly that principle rather than against it:
`deed-poll-admin` is losing its data-access layer to this service and its note form has always had a delete
button, so the operation acquired a real consumer. `NoteService.removeNote` already existed and was already
tested — this was the route it was keeping itself for. It is **Team leader or Delivery Manager (legacy admin temporarily)**, enforced the same way
the witness delete is: in `NoteService.removeNote` rather than on the route, using DELETE_NOTE.
Team leader, Delivery Manager and the temporary legacy admin each grant that capability.

Every failure answers the same envelope — `{"error": "...", "errors": [{"field": "...", "message": "..."}]}`
(`api/ApiError.java`), so a form can render a message against the input it belongs to.

`/citizen/**` has its own controller and DTO packages and is called only by `deed-poll-web`, for a signed-in citizen
(both credentials, below). Its five operations are the citizen's draft applications (`/citizen/applications`, owned by
the citizen's IDAM `uid`, kept for the Delivery Manager's draft retention setting and then deleted). They are published
under the `CitizenAuthorization` and `ServiceAuthorization` security schemes, rate limited per `uid`
(`docs/RATE-LIMITS.md`) and audited as `CITIZEN_DRAFT_CREATED`, `_DELETED` and `_EXPIRED`, field names only. A
fourth open draft is refused with 409 `TOO_MANY_DRAFTS`; submitted applications do not count. An ArchUnit rule (`NamespaceSeparationSecurityTest`) is what stops a later plan
sharing a caseworker DTO into it.

`GET /citizen/applications` is also the citizen's dashboard. Without `include` it answers the unsubmitted, unexpired
drafts, as it always has; `?include=submitted` adds the caller's submitted applications (at most 100, and a case being
deleted or deleted is absent), each with a citizen `status` (`CitizenApplicationStatus`, never the office's case state),
an `action`, the `deletable`/`paid` hints and `next_step`: null, or `{usual_days, longer_than_usual}` for a `RECEIVED`
(state `Received`) or `BEING_ENROLLED` application, how long that step usually takes from the staff figures' 90-day
median, never a count or a date. Any other `include` is 400. See
[docs/CITIZEN-DASHBOARD.md](docs/CITIZEN-DASHBOARD.md).

A sixth operation, `POST /citizen/applications/{id}/submit`, turns a paid draft into a case and queues one confirmation
email on its own ledger. Payment is a fail-closed seam (`PaymentGate`); prod
stays off. It takes adult applications (the applicant's own name, a legal representative's, or one made on behalf of an
adult who cannot complete the form, whose "Your details" answers fill the case's `representative*` columns) and a
parent's application for a minor: always a `Minor` case, with the person with parental responsibility as the contact on
the applicant and representative columns. A married minor, one aged 18 or over on the day received, or a future date
of birth is refused, and a minor aged 16 or 17 needs the minor's consent letter. The case's Fee reference is the verified GOV.UK Pay payment ID (not the `DP-` merchant reference), and
staff cannot change it on that case. See [docs/CITIZEN-SUBMIT.md](docs/CITIZEN-SUBMIT.md) and
[docs/CITIZEN-ANSWER-MAPPING.md](docs/CITIZEN-ANSWER-MAPPING.md).

Two more, `POST` and `GET /citizen/applications/{id}/payment`, start and read the draft's GOV.UK Pay payment directly
(no CFT Fees & Pay, no webhook), for the fee the Delivery Manager sets (`feeAmountPence`), frozen onto each payment.
With a GOV.UK Pay key the submit's gate is `GovUkPayPaymentGate`, which asks GOV.UK Pay itself; with no key every start
and submit is refused 503. Start refuses with submit's 400 (journey field names only) a draft submit would refuse,
before any payment is created, and the claim requires the revision it checked, so a citizen is not charged for answers that cannot become a case as they stand at start (the draft stays editable afterwards; `docs/CITIZEN-PAYMENT.md`). Starting a payment is audited as `CITIZEN_PAYMENT_STARTED`, the amount in pence only. A
draft whose payment may have taken money is never deleted by expiry. See
[docs/CITIZEN-PAYMENT.md](docs/CITIZEN-PAYMENT.md).

Three more hold the citizen's evidence on the draft (plan 20261214-citizen-5a): `POST` and
`GET /citizen/applications/{id}/documents` and `DELETE …/{documentId}`, owned stages under the staging limits, audited as
`CITIZEN_DOCUMENT_UPLOADED` and `_REMOVED` (the field name only). They answer 503 `DOCUMENT_UPLOAD_UNAVAILABLE` while
`DOCUMENT_STAGING_ENABLED` is false, the chart's value everywhere. Payment start and submit both refuse a draft missing
its required evidence (a 400 on the field); submit queues the files for the new case, and a job attaches them once it
is linked to CCD. See [docs/CITIZEN-DOCUMENTS.md](docs/CITIZEN-DOCUMENTS.md).

## Authentication

Every route requires a forwarded IDAM bearer token except a short infrastructure allowlist — `/`,
`/health/**`, `/info`, `/prometheus`, `/v3/api-docs/**`, `/swagger-ui/**`, `/favicon.ico`. See
`SecurityConfiguration.PUBLIC_PATHS`. Authentication is by omission: a route added later is protected
unless somebody adds it to that list, rather than protected when somebody remembers to.

One consequence worth knowing: an unknown path answers **401, not 404**, because authorisation runs
before routing. Which paths exist is not something an unauthenticated caller needs to learn.

Two variables must be set before any `/caseworker/**` call can succeed, and **both default to empty
so that an unconfigured environment refuses every token** rather than trusting an issuer nobody chose:

| Variable | Meaning |
|---|---|
| `IDAM_API_ISSUER_URL` | The IDAM issuer. Endpoints are discovered from it, never configured |
| `IDAM_API_AUDIENCES` | Comma-separated `aud` values that are ours. Empty refuses everything |
| `IDAM_API_ADDITIONAL_ISSUERS` | Optional comma-separated absolute `https` `iss` values accepted besides the discovered one (AAT's ForgeRock issuer). A name, not a trust root. Empty by default |

IDAM roles come from `/o/userinfo`, not from the token, and the lookup is uncached; with `ROLE_ASSIGNMENT_ENABLED` true, AM role assignments are unioned in (see below). The application maps
verified roles to explicit capabilities:

| Role claim | Privileges |
|---|---|
| `caseworker-deedpoll-team-leader` | Privacy override, note/witness deletion, shared-query management, CCD repairs, the referral queue (sending to Masters and reassigning, `ALLOCATE_REFERRALS`), management information (`VIEW_MANAGEMENT_INFORMATION`) |
| `caseworker-deedpoll-delivery-manager` | All Team leader privileges plus the entire Gazette facility, the process settings (`MANAGE_PROCESS_CONFIG`) and permanent application deletion (`DELETE_APPLICATION`) |
| `caseworker-deedpoll-admin` (deprecated) | Temporary Team leader compatibility, the referral queue included; no Gazette access, process settings or management information |

Each new role works alone. Neither grants judicial or system access. Private saved queries remain
owner-only; shared-query management does not bypass that rule. The privacy adapter derives its flag
from OVERRIDE_PRIVACY. `/caseworker/**` requires one of the caseworker area's staff roles: the chain answers 403
to any other authenticated caller, a judge included, before any capability check. The rule has no mode or setting
since OWASP plan 01 Task 12 (2026-11-17), which removed report mode and `STAFF_GATE_MODE`.
Domain capability gates then enforce independently.

All twelve Gazette HTTP operations and `GET /caseworker/cases?filter=readyForPublication`, including
its count and saved-query links, require `caseworker-deedpoll-delivery-manager`. Other authenticated
roles receive 403 before reads, outbox drain or CCD sweep; unauthenticated callers receive 401.
Ordinary case fields, conditions and visibility are unchanged. Background delivery uses durable
admission evidence and does not reauthorise an already admitted request. See the
[permission contract and rollout](docs/plans/completed/20261009-team-leader-delivery-manager.md).
Release owners should also use the [API release handoff](docs/STAFF-ROLE-RELEASE.md).

AM's organisational role assignments can be a second source of those same roles. This is off by default.
When enabled, `ctsc` adds caseworker, `ctsc-team-leader` adds Team leader (and Delivery Manager if it carries
the Gazette skill), and `judge`/`fee-paid-judge` add judicial. Only `ORGANISATION` assignments in the configured
jurisdiction and inside their begin/end window count. They are read from RAS once per request, uncached. If RAS
fails, the caller keeps their IDAM roles and nothing more. The CCD system user and `/ccd-persistence/**` never
consult it.

| Variable | Default | Meaning |
|---|---|---|
| `ROLE_ASSIGNMENT_ENABLED` | `false` | Ask RAS at all. The chart sets it false explicitly |
| `ROLE_ASSIGNMENT_URL` | `http://localhost:4096` | RAS's base URL; set by flux per environment |
| `ROLE_ASSIGNMENT_JURISDICTION` | `DEEDPOLL` | The `attributes.jurisdiction` an assignment must carry |
| `ROLE_ASSIGNMENT_GAZETTE_SKILL` | empty | The `ctsc-team-leader` authorisation that grants Delivery Manager; empty grants none |

Enabling it also needs the outbound S2S settings (`IDAM_S2S_AUTH_URL`, `DEED_POLL_API_S2S_SECRET`) and RAS
admitting `deed_poll_api`. See `CLAUDE.md` for the activation order.

`/citizen/**` is the second exception, also with a chain of its own: it admits only a verified `deed_poll_web` S2S
token **and** the citizen's own IDAM bearer for the `deed-poll-web` client (either alone is 401; another service's S2S
token is 403).

`/ccd-persistence/**` is the first exception, with a chain of its own: it is where CCD's data-store calls this
service back, so it admits an S2S token verified as `ccd_data` and nobody else, plus an IDAM user whose role
is the configured `CCD_SYSTEM_ROLE`, mapped onto the `DEED_POLL_SYSTEM` access profile. The generator's
`/callbacks/**` routes are refused to everybody. The caseworker and judicial namespaces still need no S2S.

## CCD

Each deed-poll record may be linked to one decentralised CCD case (plan 02): data-store holds the
record ID, display reference and attached supporting-document references; the relational record stays authoritative.
The linking operation, `CcdLinkingService.link`, has three triggers under one switch (plan 20261201): `CcdLinkOnCreate`
links a new record straight after `POST /caseworker/cases` has committed, waiting at most `CCD_LINKING_ON_CREATE_MAX_WAIT`
and never changing the create's answer; `CcdLinkingTimer` runs `CcdLinkingSweep` on every pod every
`CCD_LINKING_TIMER_INTERVAL`; and `CcdLinkingSweep` also runs after every `GET /caseworker/cases` has computed its answer. Each sweep takes at most
`CCD_LINKING_SWEEP_MAX_RECORDS` of the oldest unlinked records, then at most `CCD_LINKING_SWEEP_MAX_RECONCILIATIONS`
outstanding attempts, stopping at the first call CCD refuses or does not answer or once `CCD_LINKING_SWEEP_MAX_DURATION` has passed, and never changing the response
(plan 02b). **It is off by default** (`CCD_LINKING_SWEEP_ENABLED=false`), so in every deployed environment nothing
calls it unless its flux sets the switch, and outside the chart every identifier below that names CCD is a placeholder.
An outage leaves records `Pending` and retrying for about 8.5 hours before `NeedsRepair`, and each move into
`NeedsRepair` is one WARN naming the attempt id. [`docs/CCD-SMOKE.md`](docs/CCD-SMOKE.md) is the procedure for the first real environment.

| Variable | Default | What it is |
|---|---|---|
| `CCD_CASE_TYPE_ID`, `CCD_JURISDICTION_ID`, `CCD_SYSTEM_ROLE` | `DEED_POLL_PLACEHOLDER` | the definition's identifiers, and the IDAM role data-store's calls must carry |
| `CCD_DATA_STORE_URL` | `http://localhost:4452` | data-store, for the linking operation |
| `IDAM_API_URL` | `http://localhost:5000` | IDAM's API, for the system user's password grant |
| `IDAM_CLIENT_ID`, `IDAM_CLIENT_SECRET`, `IDAM_CLIENT_REDIRECT_URI` | empty | the OAuth client for that grant |
| `DEED_POLL_SYSTEM_USERNAME`, `DEED_POLL_SYSTEM_PASSWORD` | empty | the system user; an empty one is refused |
| `CASE_CREATION_ENABLED` | `true` (the chart sets `false` in prod) | whether `POST /caseworker/cases` creates a case and allocates its reference; off answers 409 and writes nothing. Off in prod (the Power App allocates from 00001 each year, and this service's counter started there too). Re-enabling it waits on `REFERENCE_SERIAL_FLOOR` being deployed to prod and checked against the Power App's current maximum serial for this year and last. Deploy enabled API before enabling the matching Admin button/form switch |
| `CITIZEN_PAYMENT_STAND_IN` | `false` (the chart sets it `false` everywhere) | selects the citizen payment stand-in, for tests and local runs only; it beats a GOV.UK Pay key |
| `GOVUK_PAY_API_KEY` | empty (the chart mounts `govuk-pay-api-key` from the vault in aat, demo and ithc; none in prod) | the GOV.UK Pay key; the key chooses the account (sandbox or live). Set, it selects `GovUkPayPaymentGate`; empty, every payment start and submit is refused 503. Never logged |
| `GOVUK_PAY_URL` | `https://publicapi.payments.service.gov.uk` | GOV.UK Pay's public API, the same for sandbox and live |
| `CITIZEN_PAYMENT_RETURN_URL` | empty (the chart sets deed-poll-web's `/payment-return` outside prod) | where GOV.UK Pay sends the citizen back, with `/{draftId}` appended; empty refuses every start |
| `GOVUK_PAY_CONNECT_TIMEOUT` / `GOVUK_PAY_READ_TIMEOUT` | `PT5S` / `PT10S` | bounded at start-up to 1–10 s and 1–30 s |
| `CITIZEN_TIMING_MIN_INTERVALS` | `20` | the fewest intervals that must have ended in the last 90 days before the citizen dashboard shows a step's usual length (`next_step`); 1 to 10000, or start-up fails |
| `CITIZEN_CONFIRMATION_DRAIN_ENABLED` / `CITIZEN_CONFIRMATION_DRAIN_INTERVAL` | `true` / `PT1M` | the timer that sends the citizen submit confirmations (off in the Jenkins preview) |
| `CITIZEN_EVIDENCE_ATTACH_INTERVAL` / `CITIZEN_EVIDENCE_ATTACH_INITIAL_DELAY` / `CITIZEN_EVIDENCE_ATTACH_BATCH` | `PT1M` / `PT1M` / `25` | the timer that attaches queued citizen evidence, on every pod, only while `DOCUMENT_STAGING_ENABLED` is true, and the most rows a run takes |
| `CITIZEN_EVIDENCE_RETRY_AFTER`, `CITIZEN_EVIDENCE_MAX_RETRY_AFTER`, `CITIZEN_EVIDENCE_MAX_ATTEMPTS`, `CITIZEN_EVIDENCE_LEASE` | `PT1M`, `PT1H`, `15`, `PT10M` | a temporary outcome's wait (times the attempts so far) and its cap, the attempt that makes a row `NeedsAttention` (about 1 h 45 min with these defaults), and a claim's lease ([docs/CITIZEN-DOCUMENTS.md](docs/CITIZEN-DOCUMENTS.md)) |
| `REFERENCE_SERIAL_FLOOR` | `50001` (the chart sets `50001` everywhere) | the first serial of each year this service allocates, and the lowest it ever allocates, so its references never duplicate the Power App's, which start at 00001. 1 to 99999, or the service refuses to start. Allocation is one upsert, `GREATEST(lastSerial + 1, floor)`, so an existing year's row below the floor moves straight to it; a serial past 99999 is refused with 409 and nothing written |
| `DEED_POLL_SYSTEM_TOKEN_MAX_AGE` | `PT30M` | the longest the system user's token is reused (it is refreshed a minute before IDAM's `expires_in` anyway); `PT0S` asks IDAM on every call |
| `IDAM_S2S_AUTH_URL`, `DEED_POLL_API_S2S_SECRET`, `S2S_SERVICE_NAME` | `http://localhost:4502`, empty, `deed_poll_api` | outbound S2S, for calls to data-store |
| `CCD_LINKING_LEASE`, `CCD_LINKING_SETTLE_AFTER`, `CCD_LINKING_MAX_ATTEMPTS`, `CCD_LINKING_RETRY_AFTER`, `CCD_LINKING_MAX_RETRY_AFTER` | `PT5M`, `PT10M`, `15`, `PT5M`, `PT1H` | how long a claim is held, how long an unknown outcome is waited on, how many refused tries, how long a refused try waits (times the tries so far), and the most any one wait may be (at least the retry wait). The defaults span about 8.5 hours of refusals before `NeedsRepair`: 5 + 10 + … + 55 minutes, then three waits of an hour |
| `TASK_SCHEDULING_POOL_SIZE` | `4` | the threads every `@Scheduled` job shares (Gazette recovery, the Master emails, referral unassignment, the deletion timers, staging cleanup and the CCD linking timer); Boot's default of one would let a stalled linking run delay all the others |
| `CCD_LINKING_TIMER_INTERVAL`, `CCD_LINKING_TIMER_INITIAL_DELAY` | `PT1M`, `PT1M` | how often each pod runs the linking sweep on its own, and how long after start-up it first does; it runs only while `CCD_LINKING_SWEEP_ENABLED` is true |
| `CCD_LINKING_ON_CREATE_MAX_WAIT`, `CCD_LINKING_ON_CREATE_MAX_CONCURRENT` | `PT5S`, `4` | how long `POST /caseworker/cases` waits for its new record's CCD link before answering anyway (inside admin's 10-second create timeout, and at most `CCD_LINKING_SWEEP_MAX_DURATION`; the link carries on after the answer), and how many such links one pod runs at once, beyond which a create leaves its record to the timer; only while `CCD_LINKING_SWEEP_ENABLED` is true |
| `CCD_LINKING_SWEEP_ENABLED`, `CCD_LINKING_SWEEP_MAX_RECORDS`, `CCD_LINKING_SWEEP_MAX_RECONCILIATIONS`, `CCD_LINKING_SWEEP_MAX_DURATION` | `false`, `2`, `5`, `PT15S` | whether this service links records to CCD cases at all (the case list request, the create and the timer alike) -- off until onboarding, because before it every attempt ends `NeedsRepair` -- how many records it links and outstanding attempts it reads per request, and how long it may run before it starts nothing more |
| `HOSTNAME` | `deed-poll-api` | who holds a claim; Kubernetes sets it to the pod's name |

`CoreCaseDataClientAutoConfiguration` is excluded on purpose: it would add a health indicator calling
data-store, and the unauthenticated `/health` aggregates every indicator, so a data-store outage would read as
this service being down. `CcdConfiguration` registers the client instead.

### Repairing attempts

Three REPAIR_CCD-protected operations under `/caseworker/ccd-attempts`, counted apart from the caseworker surface as
`CCD_ATTEMPT_PATHS`. Each needs Team leader, Delivery Manager or temporary legacy admin (403 otherwise), and neither move calls CCD or writes a
binding: the next case-list sweep does the rest.

| Method | Path | What it does |
|---|---|---|
| GET | `/caseworker/ccd-attempts` | Counts per status for the whole ledger, and a page of the attempts that are not `Linked`, longest-unmoved first. `status` narrows the page to one live status (`Linked` or anything else is a 400); `page` and `size` as the case list's, 25 by default and never more than 100 |
| POST | `/caseworker/ccd-attempts/{attemptId}/reconciliation` | Reconcile again: `NeedsRepair -> AwaitingConfirmation`, restarting the settle window |
| POST | `/caseworker/ccd-attempts/{attemptId}/retry` | Try again from scratch: `NeedsRepair -> Pending`, its tries reset — a 409 unless `canRetryFromScratch`, because an attempt that may have reached CCD could create a second case |

An unknown id is a 404, and an attempt that is not `NeedsRepair` a 409.

`POST /caseworker/citizen-evidence/{id}/retry` (REPAIR_CCD, counted apart, no body) sends a citizen's queued file that
needs attention back to `Waiting` for the attachment job, only when its document is `Uploaded`/`AttachUncertain` or
its stage is still `Queued`; anything else is 409 `NEEDS_INVESTIGATION` (or `NOT_NEEDING_ATTENTION`). Audited as
`CITIZEN_EVIDENCE_RETRIED`. See [docs/CITIZEN-DOCUMENTS.md](docs/CITIZEN-DOCUMENTS.md#staff-retry).

### Deleting an application

Three Delivery Manager-only (`DELETE_APPLICATION`) operations, counted apart from the caseworker surface as
`DELETION_PATHS`: `POST /caseworker/cases/{id}/deletion-requests` (required UUID `Idempotency-Key`; closed body
`reason`, `note`, `expectedLastChangedOn`, the case detail's `lastChangedOn` as published, so any change since is 409 `STALE_CONFIRMATION`; 202 with a `Location` and `restorableUntil`),
`GET /caseworker/application-deletions/{requestId}` (with `restorableUntil`) and
`POST /caseworker/application-deletions/{requestId}/restore` (no body; 200 `{caseId, status: "Restored"}`).
A confirmed deletion hides the application at once and changes nothing permanent until `restorableUntil`, the
confirmation time plus the Delivery Manager's `deletionGraceDays` process setting (default 14 days), frozen at
admission. Until then a Delivery Manager can restore it whole: only while it is `Pending` and cleanup has not
started, else 409 `CLEANUP_STARTED` or `RESTORE_WINDOW_CLOSED`. The stale check compares times (the later of
`modifiedOn` and the newest audited write), so a child write committing in the few milliseconds of admission can
slip past it; restore is the remedy.
202 is not deletion: only the status `Completed` is. The reason is `CREATED_IN_ERROR` or `DUPLICATE`, and the
mandatory `note` (10–500 characters) says why without the applicant's details: it is kept with the audit event for
seven years after the case is gone. After the grace period the outcome is permanent: there is no void, undo or
unfencing, the application's reference is never reused, and email Notify already accepted is not recalled. The worker and the SDK's Retain and
Dispose task both ship off: with the worker off a request stays `Pending`, and with the worker on but Retain and
Dispose off a linked request stays `InProgress`; either way it is fenced and recoverable. The worker's settings
(`APPLICATION_DELETION_WORKER_*`) are tabled in `docs/APPLICATION-DELETION.md`. Statuses, refusals and the recovery procedure are in `docs/APPLICATION-DELETION.md`.

### Deleting a document

Any member of staff the `/caseworker/**` rule admits (caseworker, Team leader, Delivery Manager, the deprecated admin
role) can permanently delete one document of an application they can open; Masters cannot, and the judicial surface
has no route. Two operations, counted apart as `DOCUMENT_DELETION_PATHS`:
`POST /caseworker/cases/{id}/documents/{documentId}/deletion-requests` (required UUID `Idempotency-Key`; closed JSON
body `reason`, free text of 1–500 characters, and `expectedDocumentVersion`, the document's `documentVersion` as
listed) and `GET /caseworker/cases/{id}/document-deletions/{requestId}`. The deletion runs in the request: 200
`Completed` when the CCD reference, the binary (CDAM `permanent=true`, or the filesystem file) and the row are all
gone, else 202 `InProgress` or `NeedsAttention` with a `Location`; a recovery sweep (`DOCUMENT_DELETION_RECOVERY_*`,
on by default) finishes an `InProgress` one. Refusals are 409 `DOCUMENT_IN_USE` (a queued email naming it, an
unverified deed preparation or a promotion), `DOCUMENT_CHANGED`, `DOCUMENT_STORAGE_UNRESOLVED`, `DOCUMENT_SHARED`,
`APPLICATION_DELETION_PENDING` and `KEY_REUSED`, and none of them changes anything. Completion writes one
`DOCUMENT_DELETED` audit event and one case note, both under the requester and with the reason. There is no grace
period and no restore. Statuses, settings, limits and the runbook are in `docs/DOCUMENT-DELETION.md`.

## Documents and uploads

Files go through the `DocumentStore` interface. `LocalFilesystemDocumentStore` remains the default, with blobs
under `DOCUMENT_STORE_ROOT`. Plan 03a adds `CdamDocumentStore`: upload as the system user, attach through a CCD
document event, download under the caller's own token and best-effort soft delete. The case must already be linked;
an upload against an unlinked case returns 409. Only `Attached` rows are downloadable on CDAM.

| Environment variable | Default | Purpose |
|---|---|---|
| `DOCUMENT_STORE` | `filesystem` | Exactly `filesystem` or `cdam`; any other value refuses startup. Filesystem also requires the environment guard below |
| `ENVIRONMENT_NAME` | empty locally; chart uses `global.environment` | Filesystem permits only `aat`, `preview`, `demo`, `ithc`, `perftest`, or an empty name with `CLUSTER_NAME` absent. Preview explicitly sets `preview` |
| `CLUSTER_NAME` | unset locally; supplied by Flux | Its presence (even empty) prevents an unnamed deployment being treated as a local run |
| `DOCUMENT_STORE_ROOT` | `data/documents` | Local development directory, gitignored |
| `CASE_DOCUMENT_AM_URL` | `http://localhost:4455` (chart: placeholder) | CDAM endpoint; local/default values are refused when CDAM is enabled outside local tests |
| `DOCUMENT_URL_BASE` | `http://dm-store:8080` | Reference URL base accepted by data-store's document URL validator; not a binary download destination |

CDAM also requires confirmed `CCD_CASE_TYPE_ID`, `CCD_JURISDICTION_ID` and `CCD_SYSTEM_ROLE`, plus the system-user
and S2S credentials used by linking. Startup rejects placeholder identifiers with CDAM enabled. Local `test` and
`cftlib` profiles can use placeholders only against loopback CDAM. Staff need CCD read permissions on the case and
document field; an authenticated API user does not automatically have these permissions.

See [the AAT procedure](docs/CDAM-SMOKE.md) and [storage recovery](docs/CDAM-RECOVERY.md).
`deedpoll_documents_storage{state="…"}` exposes counts without identifiers or tokens. The full local round trip
runs under `./gradlew cftlibTest`, with real CCD/CDAM and a WireMock dm-store. Its source-derived contract and
limitations are in `src/test/resources/dm-store-contract.md`; `./gradlew checkDmStoreSpecDrift` checks the pinned
spec against the workspace's cnp-api-docs clone.

**Not every document arrives from a caseworker.** Sending either *Forms for completion* email generates the
case's deed and stores it through the same path, as an `Outgoing` document with an applicant-facing filename
(`LOC020-change-of-name-deed-KBDP2026-00001.docx`) filed under a document type the service creates on first use.
It is generated **once per case** and never again — an applicant signs the paper in wet ink, so the bytes the
court holds and the paper in their hands cannot be allowed to differ. Filesystem sends retain transactional
rollback cleanup. On CDAM, a durable preparation freezes bytes, local identity and SHA-256 before upload;
attachment and verified read-back precede final enqueue. A refused enqueue keeps that attachment for reuse.
Later drains use a separate case-scoped service reader with fresh system/S2S credentials. Public downloads
still use the staff token, with no fallback on denial. Claims, send-start and outcomes commit separately;
a possibly-sent email stops for investigation (including emails without documents).

> **Filesystem storage is temporary and never permitted in production.** The startup guard allows only the
> exact non-production names above, or an unnamed local run with `CLUSTER_NAME` absent. Unknown names, case
> variations and an unnamed cluster deployment refuse startup. Spring profiles do not bypass it; there is no
> bypass switch. This allowance is not approval to hold real applicant documents in non-production.
> Pod disk is ephemeral, replicas
> do not share a volume, and the chart declares none — a deployed environment running this loses every
> uploaded file on the next restart and serves 404s from whichever replica did not receive the upload.
> CDAM uploads, generated deeds and correspondence reads are implemented and proven locally. Existing
> filesystem migration remains 03c. Switching backends does not migrate files in either direction.

Ship the guard and chart environment setting together. Before any rollout replaces a pod, inventory document
rows by store and filesystem file counts per pod (aggregate counts only), and resolve any preservation needs.
This change does not alter replicas, migrate documents or activate CDAM. After deployment, verify API startup,
admin readiness and upload/download round trips; local tests and chart rendering do not replace these checks.

### Durable preparation and owned staging configuration

`DOCUMENT_STAGING_MAX_TOTAL_BYTES` is required for new CDAM deed preparations even with staging disabled.
It caps all retained payloads together; failed/uncertain work consumes capacity until safely resolved.
The default zero refuses admission. Citizen draft payloads do not count against it: they count against
`DOCUMENT_STAGING_DRAFT_MAX_TOTAL_BYTES` instead, so citizens cannot stop a deed being prepared. The citizen document
routes are owned staging's one HTTP adapter; enabling staging opens them ([docs/CITIZEN-DOCUMENTS.md](docs/CITIZEN-DOCUMENTS.md)).
See [the adapter contract](docs/CDAM-CALLERS.md#task-6-implementation--owned-staging-2026-10-02).

| Environment variable | Default | Activation requirement |
|---|---|---|
| `DOCUMENT_STAGING_MAX_TOTAL_BYTES` | `0` | Positive shared durable-byte cap, agreed with database/backup owners |
| `DOCUMENT_STAGING_ENABLED` | `false` | Requires `DOCUMENT_STORE=cdam` and every setting below |
| `DOCUMENT_STAGING_RECORD_MAX_FILES` | `0` | Positive staged-file count per existing record |
| `DOCUMENT_STAGING_RECORD_MAX_BYTES` | `0` | Positive retained-byte budget per record |
| `DOCUMENT_STAGING_DRAFT_MAX_BYTES` | `146800640` | Positive retained-byte budget per citizen draft |
| `DOCUMENT_STAGING_CITIZEN_MAX_BYTES` | `220200960` | Positive retained-byte budget per citizen across all their drafts; at most the all-citizen total |
| `DOCUMENT_STAGING_DRAFT_MAX_TOTAL_BYTES` | `2147483648` | Positive retained-byte budget for every citizen's draft files together, outside `DOCUMENT_STAGING_MAX_TOTAL_BYTES` |
| `DOCUMENT_STAGING_RECORD_EXPIRY` | `0s` | Positive duration from first record admission |
| `DOCUMENT_STAGING_CLEANUP_INTERVAL_MS` | `0` | Positive fixed delay and initial delay, in milliseconds |
| `DOCUMENT_STAGING_CLEANUP_ROWS` | `0` | Positive maximum rows per scheduled run |
| `DOCUMENT_STAGING_CLEANUP_BYTES` | `0` | Per-run byte budget, at least 26,214,400 bytes |
| `DOCUMENT_STAGING_CLEANUP_TIME` | `0s` | Positive elapsed-time budget for starting cleanup work |

Durations accept Spring duration syntax such as `PT1H`; examples are syntax only, not production values.
Missing/invalid settings prevent staging startup. Citizen staging preserves 10 files per field, 20 per draft
and 7,340,032 bytes/file (`StagingPolicy`); records preserve 26,214,400 bytes/file. Owner budgets count every
retained payload: Queued, Promoting and expired ones included.
Cleanup runs independently of visits, across replicas, and deletes only expired Staged payloads, preserving
tombstones. It never expires generated preparations or uncertain promotions. Expiry differs from the unpaid
payment deadline, CDAM upload TTL and Notify link retention. Disabling staging also stops cleanup.
The [recovery and release handoff](docs/CDAM-RECOVERY.md) specifies monitoring, ownership and rollback limits.

The limits are **25 MB per file** and 26 MB per request, and they come from
`UploadPolicy.MAX_UPLOAD_BYTES` rather than from a property — the same constant derives the refusal
message ("The file must be smaller than 25MB"), and a property an environment could override would
let the limit being enforced and the limit being quoted to the caller drift apart. A consequence for
operators: declaring `MultipartConfigElement` as a bean makes **`spring.servlet.multipart.max-file-size`
inert**, so setting it changes nothing. Change the constant.

A **second, smaller limit** applies to anything sent to an applicant: GOV.UK Notify accepts 2 MB, which is
`DocumentUploads.MAX_UPLOAD_BYTES`, and a document over it is refused before `sendEmail` in a message naming the
file and its size — the client's own 413 names neither, and the refusal is what a caseworker reads on the Emails
tab.

The accepted declared types in `UploadPolicy` are PDF, JPEG, PNG, TIFF and Word DOCX. Legacy binary
Word `.doc` is refused (policy agreed 2026-10-16); existing documents are not rescanned or deleted.
Admin's matching allowlist is only a browser-facing convenience. `UploadContentPolicy` is authoritative:
`DocumentService` checks bytes before storage, and `StagingPolicy` checks before quota/payload persistence.
Content refusals are HTTP 400 with a `file` field error. The 25 MiB upload cap is unchanged.

Images and PDFs must match their declared type's signature. PDF name checks, including `#xx` escapes,
refuse `/Encrypt`, `/JavaScript`, `/JS`, `/Launch`, `/EmbeddedFile`, `/RichMedia` and `/XFA`. This is an
interim tripwire, **not a complete PDF parser**: compressed object streams can hide active names, and
matching names in comments or stream data can cause refusals. Signature checks do not prove an image
or PDF is well-formed or harmless. OLE containers are refused with guidance to upload an unencrypted `.docx`:
their signature cannot distinguish legacy `.doc` from encrypted DOCX. Non-Word or malformed ZIP packages
get a format-mismatch message, not a claim that macros were found. ZIP-based DOCX must have a normal
Word main part and no macro/ActiveX parts, `word/embeddings/` parts or external attached-template,
OLE-object or frame relationships. Ordinary external hyperlinks are allowed, never fetched by inspection.

DOCX inspection first bounds expansion to 25 MiB per entry, 50 MiB total and 1,000 entries, with at least
a 1% compressed/expanded ratio for entries over 100,000 bytes. POI's process-wide ratio, entry-size and
entry-count guards are set at application startup, before singleton reader beans are created, by
`DocumentParserConfiguration`; loading the first DOCX no longer changes global parser behaviour.
The limits are never weakened per request. Malformed or
unsupported packages fail closed. Refusal logging contains only a fixed format category, never parser
exceptions, filenames or bytes. These checks do not replace CDAM malware scanning or activate CDAM.

A narrower list decides which types are served `inline` rather than as an attachment
(`DocumentFileResponses.INLINE_MIME_TYPES`, shared by the caseworker and judicial downloads); every
download is served under `Content-Security-Policy: default-src 'none'; sandbox`. Download classification still uses stored MIME
metadata: these admission checks do not make later metadata edits safe. The separate metadata-integrity
follow-up must guard any future metadata PATCH route; there is no such public route today.

Download headers are independent of the backing store: filesystem and CDAM responses both carry
`X-Content-Type-Options: nosniff` and `Cache-Control: no-store` alongside that CSP. Disposition follows
the recorded MIME type: PDF, JPEG and PNG types are inline; Word and TIFF types are attachments.
The download path does not re-inspect file contents; new admissions pass the content policy above before
the declared type is recorded. Regression tests exercise the five accepted types plus historical `.doc`
metadata against the real local store and the CDAM WireMock journey, including conflicting upstream upload
metadata and download headers. These local tests do not establish live CDAM onboarding or malware scanning.

### Document previews

Two operations, one per surface, from the preview plan
([20261023-document-preview-rendering](docs/plans/completed/20261023-document-preview-rendering.md)), revised by its
review fixes ([20261023-document-preview-review-fixes](docs/plans/completed/20261023-document-preview-review-fixes.md))
the second review's ([20261023-document-preview-review-fixes-2](docs/plans/completed/20261023-document-preview-review-fixes-2.md))
the third's ([20261023-document-preview-review-fixes-3](docs/plans/completed/20261023-document-preview-review-fixes-3.md))
and the fourth's ([20261024-document-preview-review-fixes-4](docs/plans/completed/20261024-document-preview-review-fixes-4.md)),
and counted apart from
both surfaces' totals (`previewCaseDocument`, `previewReferralDocument`). A preview is a read-only PDF rendition for
the admin viewer. It never replaces, attaches, publishes or edits the original, which
`/file` keeps serving exactly as above.

```http
GET /caseworker/cases/{id}/documents/{documentId}/preview
GET /judicial/referrals/{referralId}/documents/{documentId}/preview
```

The judicial route carries no case id: the case comes from the referral's visibility, as for its `/file`. Both
authorise and open the original through the same caller-scoped read as `/file`, and record `DOCUMENT_PREVIEWED`
fail-closed before anything is opened, once per request. A wrong case, an unknown document or a referral the judge
cannot see is the existing 404; 401 and 403 are unchanged, and a document store that will not return the original
is `/file`'s 502.

**The source is read before any busy or unavailable refusal.** After the scope check and the format allowlist, the
original is opened (the audit row, then CDAM's own check of the caller) and spooled to the request's scratch
directory in full. Only then is the DOCX converter's configuration checked and a conversion permit taken. So a
caller the store refuses gets the download's own 403/404/502, never `PREVIEW_BUSY` or `PREVIEW_UNAVAILABLE`, and is
audited exactly as a refused `/file` is (one row); a busy or unconfigured refusal comes only for a document the
caller may read; and a slow store read holds no permit. **The 25 s budget bounds conversion and rendering, not a
stalled store read:** it is checked between spooled chunks, but a read that blocks keeps the store client's own
timeouts (CDAM buffers its response under an inactivity timeout), exactly as a download does, and there is no
watchdog. Such a read holds no conversion permit, so it cannot starve other previews.

A success is a complete `200` `application/pdf`, `inline` with the fixed filename `document-preview.pdf` and a
measured `Content-Length`, under the download's `Content-Security-Policy: default-src 'none'; sandbox`,
`X-Content-Type-Options: nosniff` and `Cache-Control: no-store`. **There is no range support**: the response says
`Accept-Ranges: none`, a `Range` header is ignored and the whole bounded PDF is returned with `200`, never `206`. A PDF is served exactly as stored, **without being parsed**: it must start with `%PDF-` and carry
`%%EOF` within its last 1,024 bytes, and otherwise is `PREVIEW_INVALID_DOCUMENT`. Its pages are not counted, and an
encrypted PDF is not detected (that needs a parse) and is served as stored; the viewer gives PDF.js no password, so
the browser never asks for one. JPEG and PNG become one page (a PNG's text chunks are never inflated); a TIFF becomes
one page per frame, in order; DOCX is converted by Docmosis Tornado's `/rs/convert`.

**A TIFF's structure is checked before any image code reads it** (`TiffStructure`, with plain bounded reads and no
`ImageIO`), because the JDK reader materialises a frame's whole directory before any of our limits apply, and
directory entries may all name the same payload bytes. The header must be `II`/`MM` with magic 42 (BigTIFF is
refused); there are at most `DOCUMENT_PREVIEW_MAX_PAGES` frame directories (over it is `PREVIEW_LIMIT_EXCEEDED`), no
directory is named twice, each has 1–64 entries of the thirteen TIFF 6.0 types, and every out-of-line payload
(type size × count, overflow-safe) lies inside the file. The header, every directory table and every payload must be
disjoint, so no bytes are shared and their total cannot exceed the file. Every StripByteCounts/TileByteCounts value
counts towards that same total, because the JDK's decompressors read each strip's declared byte count wherever its
offset points, so strips aliasing one payload cannot multiply the reads either; strip or tile offsets without byte
counts are refused. SubIFDs are refused; EXIF, GPS and
Interoperability pointers are followed and bounded identically. **JPEG-compressed TIFFs (Compression 6 and 7) are
deliberately not previewed**, and neither is any TIFF carrying JPEG data under another declared compression: a
directory holding `JPEGTables` (347) or any old-style JPEG tag (512–521, e.g. `JPEGInterchangeFormat`) is refused
whatever its `Compression`, because the JDK reader would otherwise parse the JPEG stream outside this accounting to
recover missing dimensions. For the same reason every frame must carry `ImageWidth`, `ImageLength` and
`SamplesPerPixel`; every other tag the reader can miss gets a fixed default and reads nothing. That costs some
valid files deliberately: TIFF 6.0 defaults `SamplesPerPixel` to 1, so a bilevel or greyscale scan that omits it is
not previewed
([20261024-document-preview-review-fixes-4](docs/plans/completed/20261024-document-preview-review-fixes-4.md)). These answer `PREVIEW_INVALID_DOCUMENT`, the viewer
shows its preview-unavailable state, and the original still downloads; uploads are unaffected. Every other refusal here is also `PREVIEW_INVALID_DOCUMENT`. PDFBox builds only the image
and TIFF previews, which are the service's own output. Nothing is cached or stored.

A preview that is not produced answers `{"error": "<fixed sentence>", "code": "<code>"}` (`DocumentPreviewError`,
`no-store`), and its sentence never names the file. A refusal before the preview keeps the usual `{"error"}` body.
Every refusal is JSON even to a client that sent `Accept: application/pdf`:

| Status | Code | Meaning |
|---|---|---|
| 422 | `PREVIEW_INVALID_DOCUMENT` | Damaged bytes, bytes that are not the stored type, a stored type with no preview (e.g. legacy `.doc`), a TIFF whose structure fails the pre-decode check, a JPEG-compressed TIFF (Compression 6/7) or a TIFF carrying a JPEG tag (deliberately not previewed), or a TIFF frame without its dimension tags |
| 422 | `PREVIEW_LIMIT_EXCEEDED` | A page, pixel, output or time limit below was reached; nothing partial is returned |
| 503 | `PREVIEW_UNAVAILABLE` | The DOCX converter is unconfigured, unreachable, or did not return a complete PDF |
| 429 | `PREVIEW_BUSY` | Every conversion permit on this pod is in use; `Retry-After` says when to try again |

Every failure leaves the original download working. Both operations publish the limits below as
`x-document-preview-limits` in the OpenAPI document, read from the running configuration. The limits are preview
limits only: none of them changes upload
acceptance, original downloads or the staging cap.

| Environment variable | Default | Purpose |
|---|---|---|
| `DOCUMENT_PREVIEW_REQUEST_BUDGET` | `25s` | Conversion and rendering, checked between spooled chunks of the original but not bounding a stalled store read (above); must be under the gateways' 30 s |
| `DOCUMENT_PREVIEW_MAX_OUTPUT_BYTES` | `52428800` (50 MiB) | Largest preview PDF served. The input ceiling is the upload's 25 MiB and is not configurable here |
| `DOCUMENT_PREVIEW_MAX_PAGES` | `100` | Most pages in one preview. Enforced here only for the previews this service builds (JPEG, PNG and TIFF frames, published as `maxPagesEnforcedFor`); a PDF or converted DOCX is served uncounted, and the admin viewer enforces it through PDF.js's `numPages` before rendering (`maxPagesEnforcedByViewerFor`) |
| `DOCUMENT_PREVIEW_MAX_FRAME_PIXELS` | `25000000` | Most decoded pixels in one image or TIFF frame, checked before decoding; a PNG or TIFF frame's decoded bytes are also held to four a pixel of this (so a 16-bit RGBA frame may have half as many). A tiled TIFF frame's declared tile (`TileWidth × TileLength`) is held to the same limit before decoding, because the reader allocates a tile unclamped (a strip is clipped to the frame, so `RowsPerStrip` past the height is legal and needs no check). A TIFF's orientation is read from its directory entry by entry, never through `getImageMetadata` |
| `DOCUMENT_PREVIEW_MAX_CONCURRENT_CONVERSIONS` | `3` | Non-PDF previews at once per pod; there is no queue |
| `DOCUMENT_PREVIEW_MAX_CONCURRENT_PREVIEWS` | `8` | Previews of any format, PDFs included, holding scratch at once per pod, from the store's answer until the response is written; bounds the pod's preview scratch (each holds at most the 25 MiB input and the output ceiling). Over it is `PREVIEW_BUSY`; there is no queue |
| `DOCUMENT_PREVIEW_BUSY_RETRY_AFTER` | `5s` | `Retry-After` on `PREVIEW_BUSY`, between 1 and 60 s |
| `DOCMOSIS_URL` | empty | Converter base, e.g. `https://docmosis.<env>.platform.hmcts.net`. Empty is unconfigured; a set value that is not an `https` base refuses startup |
| `DOCMOSIS_ACCESS_KEY` | empty | Tornado access key, sent only in the request body; never logged |
| `DOCMOSIS_CONNECT_TIMEOUT` / `DOCMOSIS_READ_TIMEOUT` | `3s` / `20s` | Together within the request budget, and never longer than what is left of it |

With either Docmosis setting empty the service starts as normal and only a DOCX preview answers
`PREVIEW_UNAVAILABLE`, and only after its original has been read under the caller's own token and recorded as
`DOCUMENT_PREVIEWED`, so a caller the store refuses gets the download's 403, 404 or 502 instead.

A DOCX is first held to the upload's content checks, so a malformed, encrypted or macro-enabled package is
`PREVIEW_INVALID_DOCUMENT` and is never sent. The conversion is one `multipart/form-data` POST to
`{DOCMOSIS_URL}/rs/convert` (`accessKey`, `outputName=preview.pdf`, `file` named `document.docx`), with no retry
and no redirect followed. The body is one-shot, so OkHttp never resends it, not even for a `503` with
`Retry-After: 0`: a conversion reaches Tornado at most once. Only a `2xx` `application/pdf` body inside the output ceiling, starting `%PDF-` and ending
`%%EOF` is served, unparsed and uncounted, as an original PDF is. A Tornado `413` is
`PREVIEW_LIMIT_EXCEEDED`, the budget running out is `PREVIEW_LIMIT_EXCEEDED`, and every other status, timeout,
broken transfer or unusable body is `PREVIEW_UNAVAILABLE`. Logs carry the status or an exception class only.
Automated tests use WireMock: they prove the protocol and bounds, not Word layout or fonts on the real converter.

The chart sets neither Docmosis variable yet: a `keyVaults` entry for a secret the vault does not hold fails the
deploy, so the endpoint, the `docmosis-access-key` secret and the converter's fonts are provisioned first. That
provisioning, the producer artifact handed to admin and the AAT acceptance steps are in
[docs/DOCUMENT-PREVIEW-SMOKE.md](docs/DOCUMENT-PREVIEW-SMOKE.md), prepared and not run.

## Plugins

The project contains the following plugins:

  * HMCTS Java plugin

    Applies code analysis tools with HMCTS default settings. See the [project repository](https://github.com/hmcts/gradle-java-plugin) for details.

    Analysis tools include:

    * checkstyle

        https://docs.gradle.org/current/userguide/checkstyle_plugin.html

        Performs code style checks on Java source files using Checkstyle and generates reports from these checks.
        The checks are included in gradle's *check* task (you can run them by executing `./gradlew check` command).

    * org.owasp.dependencycheck

        https://jeremylong.github.io/DependencyCheck/dependency-check-gradle/index.html

        Provides monitoring of the project's dependent libraries and creating a report
        of known vulnerable components that are included in the build. To run it
        execute `gradle dependencyCheck` command.

  * jacoco

    https://docs.gradle.org/current/userguide/jacoco_plugin.html

    Provides code coverage metrics for Java code via integration with JaCoCo.
    You can create the report by running the following command:

    ```bash
      ./gradlew jacocoTestReport
    ```

    The report will be created in build/reports subdirectory in your project directory.

  * io.spring.dependency-management

    https://github.com/spring-gradle-plugins/dependency-management-plugin

    Provides Maven-like dependency management. Allows you to declare dependency management
    using `dependency 'groupId:artifactId:version'`
    or `dependency group:'group', name:'name', version:version'`.

  * org.springframework.boot

    http://projects.spring.io/spring-boot/

    Reduces the amount of work needed to create a Spring application

  * hmcts.ccd.sdk

    https://github.com/hmcts/ccd-config-generator

    The decentralised CCD SDK. Its BOM versions `decentralised-runtime`, and it adds the task that writes the
    CCD definition with no database:

    ```bash
      SPRING_PROFILES_ACTIVE=config-gen ./gradlew generateCCDConfig
    ```

  * com.github.hmcts.rse-cft-lib

    https://github.com/hmcts/rse-cft-lib

    The in-process CFT stack that `./gradlew cftlibTest` runs the linking operation against. Local only: nothing
    in `build`, `check` or the Jenkinsfile runs it. Both plugins and their dependencies resolve from HMCTS's
    Azure Artifacts feed, declared in `settings.gradle` and `build.gradle`.


  * com.github.ben-manes.versions

    https://github.com/ben-manes/gradle-versions-plugin

    Provides a task to determine which dependencies have updates. Usage:

    ```bash
      ./gradlew dependencyUpdates -Drevision=release
    ```

## Building and deploying the application

### Building the application

The project uses [Gradle](https://gradle.org) as a build tool. It already contains
`./gradlew` wrapper script, so there's no need to install gradle.

**Requires JDK 21.** `build.gradle` pins the toolchain and the runtime image is
`base/java:21-distroless`; an older JDK fails before compiling anything, because Gradle has no
resolver configured to download a 21 toolchain for itself.

To build the project execute the following command:

```bash
  ./gradlew build
```

### The database, and what the tests need from Docker

The service uses Postgres, with the schema owned by Flyway (`src/main/resources/db/migration`).
`docker compose up` starts a local Postgres alongside the API; it is published on **5433**, not
5432, because the sibling `deed-poll-admin` stack already binds 5432 and both are routinely
running at once.

Tests never touch that database. Anything needing one starts a throwaway Postgres via
Testcontainers, so `./gradlew build` requires a working Docker but no local setup.

Jenkins explicitly enables the PostgreSQL-backed tests on PR and master builds. The CNP library
selects the environment's Ubuntu worker; its image includes Docker and its startup configuration
grants `jenkinsssh` access. A `before('test')` check verifies daemon access, and Testcontainers uses
the HMCTS ACR image mirror after the shared pipeline logs in. Unit and integration coverage feed
the same JaCoCo XML report for Sonar; both sets of test results are published to Jenkins.

`INTEGRATION_TESTS_ENABLED=false` remains available for a local Docker-free run. It excludes
database-backed tests and is not equivalent to the CI coverage run. An unavailable Docker daemon
in Jenkins fails the build rather than falling back to that partial suite.

Two things can make Testcontainers fail on a developer machine for reasons unrelated to the
code, both when the build itself runs inside a container that shares the host's Docker daemon:

- **Ryuk, the resource reaper, cannot be reached.** It listens on IPv6 inside its container,
  and some Docker Desktop configurations do not forward that. Export
  `TESTCONTAINERS_RYUK_DISABLED=true`; containers are still removed on a clean JVM exit, only
  crash-cleanup is lost. This is deliberately **not** set in the repo, so CI keeps the reaper.
- **Published ports are not forwarded.** The test harness already handles this by reaching
  containers over the Docker bridge network in preference to their published port — see
  `ContainerDatabase` for the detail.

### Abuse limits

V37 adds `deedpoll_request_budget`, the per-subject counters behind `429` on search, email preview, email send,
upload and the Gazette routes. `RATE_LIMIT_MODE` (`off`/`observe`/`enforce`, default `observe`) switches only
those budgets. Three limits enforce whatever the mode (as does the conversion permit under Document previews,
above): the per-pod in-flight upload cap (`RATE_LIMIT_UPLOAD_IN_FLIGHT`), the daily per-case, per-template
email cap (`EMAIL_MAX_PER_CASE_PER_TEMPLATE_PER_DAY`, default 3; a fourth distinct-key send is a `409`, a replayed key is still `200`) and the case list statement
timeout (`LIST_STATEMENT_TIMEOUT`), and management information's (`MI_STATEMENT_TIMEOUT`, 10 s, which also bounds the citizen dashboard's internal step-timing query). See [docs/RATE-LIMITS.md](docs/RATE-LIMITS.md).

### The audit trail

V36 adds `deedpoll_audit_event` (who, when, action, entity, case and field names; kept 7 years) and
`deedpoll_audit_event_value` (before/after values, disposed with the case). Row triggers make both append-only;
only the two `SECURITY DEFINER` disposal functions can delete. `deedpoll_audit_dispose_case_values` is called only
when a Delivery Manager's application deletion is finalised; nothing schedules `deedpoll_audit_dispose_events_before`
yet. Every
caseworker and judicial write records an event in its own transaction, so a failed audit insert rolls the change
back. A case view is audited and fails open; a document download or preview is audited, each under its own action,
and fails closed. Authentication and
authorisation failures are logged by `SecurityEvents` with identifiers only. No endpoint reads the trail yet.

### Running the application

Create the image of the application by executing the following command:

```bash
  ./gradlew assemble
```

Note: Docker Compose V2 is highly recommended for building and running the application.
In the Compose V2 old `docker-compose` command is replaced with `docker compose`.

Create docker image:

```bash
  docker compose build
```

Run the distribution (created in `build/install/deed-poll-api` directory)
by executing the following command:

```bash
  docker compose up
```

This will start the API container exposing the application's port
(set to `4550` in `application.yaml`).

In order to test if the application is up, you can call its health endpoint:

```bash
  curl http://localhost:4550/health
```

You get a status and nothing else:

```
  {"status":"UP"}
```

That is deliberate, and it is worth knowing before you go looking for the missing detail. This endpoint
is on the unauthenticated allowlist and it aggregates *every* registered contributor — including ones
nobody here chose, such as Boot's auto-configured `diskSpace`, whose details name the pod's absolute
filesystem path and its free bytes. So `management.endpoint.health.show-details` is `never` at the
endpoint level, and the two probe groups re-enable details only for themselves, where the include list
is closed and what can be published is reviewable. Use `/health/readiness` when you want the breakdown.

### The two probes, and why they differ

There are two Kubernetes probes and they deliberately do not check the same things.

```bash
  curl http://localhost:4550/health/readiness
  curl http://localhost:4550/health/liveness
```

**Readiness** — should traffic come to this pod? This is the one that shows its working:

```
  {"status":"UP","components":{
    "db":{"status":"UP"},
    "deedPollSchema":{"status":"UP","details":{"tables":36}},
    "readinessState":{"status":"UP"}}}
```

It checks the database twice over: `db` is `DatabaseHealthIndicator` and `deedPollSchema` asks whether
every table in `DeedPollSchema.DEED_POLL_TABLES` is actually there. A connection check alone passes against an unmigrated
database, where the probe stays green while every request 500s.

`db` is ours rather than Spring Boot's — `management.health.db.enabled` is `false` — because Boot's
`DataSourceHealthIndicator` reports a failure as `Health.down(exception)`, and a JDBC message names the
host, the port, the database and the user it failed to authenticate. This group runs with
`show-details: always` on an endpoint that takes no credential, so that message is logged and not
published; a healthy `db` therefore has no details at all. When a table is missing the response
**names it**, so a page that says "readiness DOWN" comes with the diagnosis attached rather than
needing one:

```
  {"status":"DOWN","components":{
    "db":{"status":"UP"},
    "deedPollSchema":{"status":"DOWN","details":{
      "error":"the deed-poll schema is incomplete. Has the migration job run?",
      "missingTables":["deedpoll_notes","deedpoll_witness"]}},
    "readinessState":{"status":"UP"}}}
```

**Liveness** — should this process be killed and restarted? It checks nothing but the process
answering, on purpose. Restarting cannot create a missing table and cannot fix someone else's
database, so putting the database in liveness turns a blip into a rolling restart of every replica
and destroys the pods that would have recovered on their own.

Both are public, because Kubernetes has no token to present. `uk.gov.hmcts.reform.deedpoll.health`
and the `management.endpoint.health.group` block in `application.yaml` are the two places this is
written down; `HealthProbeTest` asserts it over HTTP, including that readiness answers **503** and
not 200 when the database is unreachable.

**Kubernetes does not consult them yet.** The chart is now `charts/deed-poll-api`, with this service's
name, image and ingress host, but no probe path is configured — so these endpoints are tested and not
yet wired. Naming the two paths is part of the outstanding deployment onboarding.

### Gazette publication foundation

`GET /caseworker/cases?filter=readyForPublication` uses the working predicate
`publishToLondonGazette=true AND dateNoticeSentToLondonGazette IS NULL AND state=Enroled`,
excluding `type=DeedOfRelinquishment`. Other types, including unset types, retain their
existing behaviour. The exclusion applies before pagination and to the total used by admin
for its ready count.
The default sort is `dateEnroled:asc`; an explicit `sort` overrides it. Existing `where`,
search and pagination still apply. Unknown or repeated filter values fall back to `all`.
The filter is also accepted by saved-query create/update requests and is available to
callers with case-list access. This implementation does not constitute new business sign-off.

| Method | Path | Access and response |
|---|---|---|
| GET | `/caseworker/gazette-settings` | Delivery Manager-only current recipient, revision and change attribution |
| PUT | `/caseworker/gazette-settings` | Delivery Manager-only recipient update with optimistic revision check |
| GET | `/caseworker/gazette-notices` | Requires `caseworker-deedpoll-delivery-manager`; other authenticated roles receive 403. Returns paged publication history |

History accepts `page` (1-based, default 1) and `size` (default 25, capped at 100),
using the existing paging validation. It returns `batches`, `page`, `size`, `total`
and `totalPages`. Each batch exposes `batchId`, `sentAt`, `sentBy` (display name), `caseCount`,
`referenceNumbers` and `referencesTruncated`. References are frozen on the audit membership,
with a preview of at most 100 per batch in lexical display order (not numerical reference or send order).
`referencesTruncated` is true when more members exist; `caseCount` remains the full frozen count.
The query limits membership in PostgreSQL before loading it into memory. References are never
read from today's case. Batches are newest first, with descending
batch UUID as the equal-timestamp tie-breaker. There is no custom filtering or sorting.
An empty history returns an empty `batches` array and zero totals. Neither subject IDs
nor request IDs are published.

Recipient settings start unset at revision 0. `PUT` takes only `recipientEmail` and
`revision`: one validated email address (trimmed, maximum 254 characters and 64 for
the local part) and the integer revision returned by `GET`. Blank/null recipients
are refused. A stale revision returns 409 without changing the setting. Saving an
unchanged address at its current revision is a no-op. V33 persists the singleton
and an append-only application change history with previous/new addresses, UTC
change time and verified caller subject/display name. Subject IDs are not exposed.
Settings and their audit change commit in one transaction; concurrent first saves
have only one winner. The settings endpoint sends no email. Future batch sending
must check the confirmed settings revision and snapshot its accepted recipient.

V31 adds the batch and membership audit tables, including database-enforced request-ID
uniqueness. V32 adds indexes for case membership checks and bounded reference previews.
The request ledger persists reservations, ownership and delivery evidence, with atomic
local case-date/history/note settlement. Active requests block case edits; retained
request evidence prevents deletion. Uncertain outcomes keep reservations.

| Method | Path | Behaviour (Delivery Manager-only) |
|---|---|---|
| POST | `/caseworker/gazette-notice-previews` | Check up to 100 distinct cases, recipient and configuration; return counts, references and a 30-minute confirmation token |
| POST | `/caseworker/gazette-notices` | Submit one confirmed batch when enabled; repeated key/body/subject reads status without another send |
| GET | `/caseworker/gazette-notice-requests` | Paged request statuses; optional exact state filter |
| GET | `/caseworker/gazette-notices/{batchId}` | Current request or legacy sent status; unavailable legacy facts are null |
| GET | `/caseworker/gazette-notices/{batchId}/cases` | All frozen references, paged at 25 by default, capped at 100 |

Preview writes no evidence or files. Domain admission rechecks the fingerprint and
recipient revision under locks and captures immutable mapped values for spreadsheet
generation. The [clean templates](src/main/resources/gazette-templates/README.md)
retain visible columns and blank missing values. No live-case reread is needed to
produce files after admission. No export/archive endpoint exists.

A repeated HTTP request uses its original UUID `Idempotency-Key` and exact body.
202 means preparing/sending; 200 means a terminal status, **not necessarily sent**.
Both return a status Location. Read `state` and fixed `failureCode`; never use a new
key to work around uncertainty. Subjects, request keys, owner claims and provider
receipts are not published. Sent means accepted by Notify, not delivered or published.

`GAZETTE_ENABLED` defaults false; provisioned previews also need the configured
recipient, the three-sheet `NOTIFY_TEMPLATE_GAZETTE` template and
existing Notify key/reply-to/retention settings. Disabled or incomplete configuration
returns 503 `GAZETTE_UNAVAILABLE` before admitting a new request. Existing requests
remain readable and repeatable while delivery is disabled. `NOTIFY_TEMPLATE_GAZETTE_FOUR_SHEETS`
is the four-sheet template, read only to resend a batch sent with four sheets; unset, only such a
resend is refused, and new batches still preview and send.

The originating POST generates all required files, commits send authority, then sends
one email with up to three plain spreadsheet download links (Adult, Adult referred and Minor, one per non-empty group; every minor is in the one Minor sheet); the files carry no password, as Notify's link, confirmation and expiry protect them (ADR-0014). Known refusals (400/403/429) end `NotSent`; ambiguous
responses or failed local acceptance settlement stop as `Uncertain`. No request is
automatically sent again. Recovery runs independently every minute, settling at most
25 expired requests per pass without calling Notify. It releases expired preparation
reservations and retains every possible-send reservation. The prepared workbooks are stored
(`deedpoll_gazette_request_file_content`) for `GAZETTE_FILE_RETENTION_DAYS` (default 90, 1 to 365) after the send,
then deleted by a sweep (`GAZETTE_FILE_EXPIRY_*`); `POST /caseworker/gazette-notices/{batchId}/resends` re-sends a
`Sent` batch's stored files with fresh links to the current recipient, once at a time, never retried after an
unknown outcome. The files are stored as sent, expire together and are reused unchanged by a resend; a four-sheet batch is resent as sent, under `NOTIFY_TEMPLATE_GAZETTE_FOUR_SHEETS`, and a batch sent before V60 cannot be resent (`FILES_UNAVAILABLE`). Upload values stay in memory.

Gazette uses a dedicated HTTP transport with connection retries and redirects disabled,
a non-replayable body, 5-second connect, 30-second read/write and 60-second call timeouts.
It connects directly; deployment egress must allow this and must not replay POSTs.
Activation still requires Notify provisioning, support ownership and controlled
recipient/download evidence. See the [delivery and recovery runbook](docs/GAZETTE-RECOVERY.md).

See the active [parent plan](docs/plans/gazette-1-ready-list-and-batch-send.md),
[ledger evidence](docs/plans/completed/gazette-1c-request-ledger-and-guards.md) and
[preview/status implementation](docs/plans/completed/gazette-1d-preview-admission-and-status.md), and
[delivery/recovery evidence](docs/plans/completed/gazette-1e-delivery-and-recovery.md).

### Process settings

Values a Delivery Manager adjusts while the service runs, with no release. The processing window was V40's referral
claim window, and is now how long a Master has to give a direction before the referral is returned to the office.
V42 added the reminder interval, the cap and the two referral windows; V46 made the cap one total across every Master
and renamed it `windowCap`. The [referral queue](#the-referral-queue) and its send read the cap and the windows; the
[Master emails](#master-emails)' reminder reads the reminder interval.

| Method | Path | Access and response |
|---|---|---|
| GET | `/caseworker/process-settings` (`getProcessSettings`) | `MANAGE_PROCESS_CONFIG` (Delivery Manager only): every value below, `revision` and the last change's attribution |
| PUT | `/caseworker/process-settings` (`updateProcessSettings`) | The same capability; requires `referralClaimExpiryMinutes` and `revision`, and takes the six V42 keys and `deletionGraceDays` and `draftRetentionDays` optionally |
| GET | `/caseworker/process-settings/bank-holidays` (`listBankHolidays`) | Any staff role: `date` and `name`, ordered by date |
| POST | `/caseworker/process-settings/bank-holidays` (`addBankHoliday`) | `MANAGE_PROCESS_CONFIG`; `{date, name}`, 409 on a listed date |
| DELETE | `/caseworker/process-settings/bank-holidays/{date}` (`removeBankHoliday`) | `MANAGE_PROCESS_CONFIG`; 204, or 404 on an unlisted date |
| GET | `/caseworker/masters` (`listMasters`) | Any staff role: `{masters}` — each entry's `id`, `name`, `email`, `available`, `linked` and `revision`, ordered by name. The window and its counts are the [referral queue](#the-referral-queue)'s |
| POST | `/caseworker/masters` (`createMaster`) | `MANAGE_PROCESS_CONFIG`; `name`, `email` and optionally `available` |
| PATCH | `/caseworker/masters/{id}` (`updateMaster`) | `MANAGE_PROCESS_CONFIG`; any of `name`, `email`, `available`, with `revision` |

| Setting | Wire name | Bounds | Seed |
|---|---|---|---|
| Processing window | `referralClaimExpiryMinutes` (kept for admin) | 1,440–43,200 minutes (1–30 days) | 10,080 (7 days) |
| Reminder interval | `reminderIntervalHours` | 1–168 hours | 48 |
| Cap per window, across every Master | `windowCap` | 1–100 | 10 |
| Morning window | `morningWindowStart`, `morningWindowEnd` | `HH:mm` on the quarter hour, `Europe/London` | 07:00–10:30 |
| Afternoon window | `afternoonWindowStart`, `afternoonWindowEnd` | the same | 14:00–14:30 |
| Application deletion grace period | `deletionGraceDays` | 1–90 days | 14 |
| Citizen draft retention | `draftRetentionDays` | 1–90 days | 30 |
| Citizen application fee | `feeAmountPence` | 1–100,000 pence | none (NULL until set) |

Each window's start must be before its end, and the morning end before the afternoon start. V50's
`deletionGraceDays` is read at each [application deletion](#deleting-an-application)'s admission and frozen onto the
request, so a change applies only to deletions confirmed after it; it is optional on the PUT. V58's
`draftRetentionDays` is read at each citizen draft save, which stores the draft's `expires_at` (never past 90 days from
creation), so a change applies only to drafts saved after it; it is also optional on the PUT. V64's `feeAmountPence` is NULL
until a Delivery Manager sets it, and while it is NULL no citizen payment can be started. It is frozen onto each
payment at its start, so a change applies only to payments started after it ([docs/CITIZEN-PAYMENT.md](docs/CITIZEN-PAYMENT.md));
it is optional on the PUT too. The six V42 keys are
optional for one release, so an admin that sends only the window and `revision` keeps working; an absent key leaves
its value alone. V42 re-seeded the window to 7 days only where the row was still at revision 0; a value a Delivery
Manager had chosen below a day was raised to 1,440 minutes with a history row attributed to the service account, and
any other chosen value was kept. A value out of bounds, an unknown key or a missing revision is a 400 naming its
field. A stale revision is a 409 and changes nothing, even when the values are unchanged; unchanged values at the
current revision are a no-op. Each changed value writes one `deedpoll_process_settings_change` row with the old and
new values and the caller's subject and display name, and each PUT one `PROCESS_SETTINGS_CHANGED` audit event naming
the fields only, because the audit trail holds no values for an entity with no case. The subject is never published.
There is no cache: the sweep reads the stored value each time it runs, so once every replica runs this version a
change applies to every assignment at once; a sweep already running finishes with the value it read. Lowering the window
releases nothing by itself; the next sweep does. A missing row fails the sweep rather than falling back to a default.
`deedpoll.referrals.claim-expiry` and `DEEDPOLL_REFERRAL_CLAIM_EXPIRY` no longer exist.

**Bank holidays** are V42's seed of GOV.UK's England and Wales dates for 2026–2028, copied by hand; nothing fetches
them. A working day is Monday to Friday and not listed. Adds and removes are audited as `BANK_HOLIDAY_ADDED` and
`BANK_HOLIDAY_REMOVED` with field names only. Dates after 2028 must be added before the referral windows reach them.

**The Masters list** holds a name, a unique email (compared without case) and an available flag. There is no delete:
a Master who leaves is made unavailable. A Master is linked to their IDAM account on their first judicial request,
when a judicial caller's IDAM email matches an unlinked entry; linking is conditional, so it happens once, and is
audited as `MASTER_LINKED` by the system. Adds and edits are audited as `MASTER_ADDED` and `MASTER_CHANGED` with field
names only; an email change on a linked entry also names `linked`. Linking also gives the Master the referrals
assigned to the entry while it was unlinked, and attaches the referrals that account claimed before V43. Changing a
linked Master's email unlinks it and takes the old account off the entry's undirected referrals, so the new address
gets them when it signs in. A duplicate email is a 409 on
`email` that does not echo the address. The linked IDAM subject is never published, and the caller's email is never
logged or audited.

**Activation rule.** During the rolling deployment that brings V40, pods still on the previous version read the old
yaml window (`PT2H` unless the environment overrode it) and ignore the stored one. So nobody edits the process settings until every old api pod is
replaced, and admin does not deploy its settings page until this api serves on every replica in that environment.
Raising the window afterwards cannot restore a claim the sweep has already released.
V42 has the same rule. Its re-seeded seven-day window reaches every pod's sweep as soon as the migration runs, but a
pod still on the previous version validates a `PUT` against the old 30–1,440 minute bounds, which the database now
refuses below 1,440, so such a save is a 500 rather than a 400. Admin's copied spec needs a refresh before its
settings page sends the wider range or the six new keys.
V43 (referral assignment) rewrites no data. A referral `Claimed` before it stays with its claimer, counts its
processing window from `claimedAt`, and is attached to that judge's Masters-list entry when they link. An existing
`Open` referral leaves every judge's view until a caseworker assigns it, and an admin that still reads the pool sees
it empty, so the office sends it from the referral queue (V46, below).
V46 (plan F1) renames the cap to `windowCap` with no alias, so a settings `PUT` still sending `masterWindowCap` is a
400 for an unknown key; history rows already written keep the old field name. Raising takes no Master, and the
Masters list loses its `window` and `cap`. Admin plan Fa1 deploys alongside, and AAT is briefly inconsistent between
the two deploys; admin's copied spec needs a refresh. The rename is not backward compatible for the api either: a
preview runs against AAT's database, so once a preview has applied V46, AAT's api on the previous version cannot
read the process settings (the processing-window sweep, the reminders, referral assignment and the settings page)
until this version reaches AAT. Merge and deploy promptly after the preview.

### The OpenAPI document

Published at `/v3/api-docs`, and browsable at `/swagger-ui.html`. `springdoc.packagesToScan` covers
`…deedpoll.api`, so a controller is documented by being in the package it belongs in rather than by
somebody remembering to add it. `OpenAPIPublisherTest` writes the document to
`/tmp/openapi-specs.json` by default (the pipeline contract). For an isolated local run, set
`OPENAPI_OUTPUT_PATH` to an absolute filename in an existing worktree-specific evidence directory. It asserts the caseworker, judicial and admin surfaces —
both operation counts and every path — rather than merely being served.

`OpenAPIConfiguration` declares `servers: [{ url: "/" }]`, resolved against the origin serving the API
document ([OpenAPI relative URLs](https://spec.openapis.org/oas/v3.1.0.html#relative-references-in-urls)).
Swagger's requests therefore stay on that host and scheme instead of a generated localhost URL or a
fixed environment. The publisher test checks global, path and operation server declarations for both
HTTP and HTTPS document requests. Consumers of a downloaded artifact must supply their API base URL;
admin already uses `DEED_POLL_API_URL` independently of this metadata.

`OpenAPIForbiddenResponses` publishes a shared `Forbidden` response (the `ApiError` body) as the 403 of every
operation under a `StaffArea`, selected by `StaffArea.of` so a new staff route is covered by being where it belongs.
`GET /`, `GET /me`, an operation with an empty `security` override and one that already declares its own 403 are
left alone. This documents existing behaviour only; no runtime change. `OpenAPIForbiddenResponsesTest` and
`OpenAPIPublisherTest` assert it. The Fortify rescan and refreshing deed-poll-admin's copied `openapi.json` are
separate follow-ups.

This is a documentation correction, not TLS enforcement: a document served over HTTP still resolves
to HTTP. No runtime TLS rollout is required for this change. Fortify acceptance of the relative URL
must be retested; transport security still needs verified deployment/network evidence before finding
`3B96C2B66F875E1E836CEAB415F8EA96` can be closed.

**Nothing currently consumes that file.** The enabled `integration` source set produces it during
Jenkins `check` and a local `./gradlew integration`, but `Jenkinsfile_CNP` has no publishing step.
Restoring the publish to
[`hmcts/cnp-api-docs`](https://github.com/hmcts/cnp-api-docs) is an accepted outstanding gap — see
`docs/RESUME.md`.

### Alternative script to run application

To skip all the setting up and building, just execute the following command:

```bash
./bin/run-in-docker.sh
```

For more information:

```bash
./bin/run-in-docker.sh -h
```

The script sets **no** environment variables of its own — it runs `./gradlew clean` / `assemble` when
asked and then `docker compose up`, so `-c` and `-i` are the only options that do anything and the
"Available parameters" block is empty. Configuration comes from `docker-compose.yml` and `.env`; see
[Authentication](#authentication) for the two variables a caseworker call needs.

Whenever any variable is changed, or any other script regarding docker image/container build, the suggested way to ensure all is cleaned up properly is by this command:

```bash
docker compose rm
```

It clears stopped containers correctly. Might consider removing clutter of images too, especially the ones fiddled with:

```bash
docker images

docker image rm <image-id>
```

There is no need to remove postgres and java or similar core images.

## License

This project is licensed under the MIT License - see the [LICENSE](LICENSE) file for details
