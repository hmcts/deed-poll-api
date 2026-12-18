# Plan: Team leaders edit the staff guidance (api half)

## Overview

The staff guidance (job cards) is 20 guides that admin ships as typed English data in `src/guidance/content/`.
Wording changes go through a pull request (Steve, 2026-12-07). **Steve replaced that on 2026-12-18:** Team leaders and
Delivery Managers will edit the guidance themselves in admin, from a library of every guide. They can make small
tweaks and add paragraphs, keep a draft, preview it, publish it, and restore an earlier version.

Admin has no database, so the content moves here. This plan adds:

- the guide, draft and version tables, seeded with today's 20 guides as version 1 of each;
- read routes for every staff member and every Master (the published guide);
- edit routes gated on a new capability, `EDIT_GUIDANCE`: the library, the draft, publish, discard, versions and
  restore;
- the text rules and length limits, refused per field.

**Admin (its own later plan) does everything a person sees:** the library grouped by process stage, search, the
block-by-block editor, the preview, the comparison of two versions, and the switch of the reader pages from the
shipped data to these routes. **Deploy order: this api first.** Nothing calls these routes until admin ships, and
admin's shipped guides stay what readers see until then.

Every decision below was settled by Steve on 2026-12-18 (the record is in the workspace's
`.context/deed-poll-admin/guidance-editing/DECISIONS.md`), except those marked *(plan default)*. Those follow from
Steve's decisions and this repository's rules.

## Context (read these before changing anything)

| What | Where |
|---|---|
| Binding rules | `CLAUDE.md`, read in full first. Especially: never edit a committed Flyway migration; a new write path must call `AuditTrail` (`@AuditedAs`); never `@WebMvcTest`; never return an entity from a controller; keyed write bodies; no concatenated SQL |
| Capabilities and roles | `domain/auth/Capability.java`, `domain/auth/Role.java`, `domain/auth/RoleCapabilities.java` (the Delivery Manager inherits the Team leader's grants; `LEGACY_ADMIN` is frozen), `RoleCapabilitiesTest`, `CurrentUser.require` / `requireAnyRole` |
| Areas | `config/StaffArea.java`, `config/SecurityConfiguration.java` (`ANY_AUTHENTICATED_PATHS` is `/me` only and stays so), `StaffAccessRulesTest` |
| Two routes, one per area (precedent) | The document previews: `/caseworker/cases/{id}/documents/{documentId}/preview` and `/judicial/referrals/{referralId}/documents/{documentId}/preview`, `OpenAPIDocumentPreviews.PATHS`, `StaffAccessRulesTest` |
| The closest analogue | Masters: `CaseworkerMastersController`, `domain/masters/MasterService.java` (revision check under `FOR UPDATE`, the stale check before the no-op check, `invalid(field, message)`, `refuseUnknown`, author stamping, the audit entry), `repository/MasterRepository.java` (compile-time SQL constants), `V42`. Process settings for the change-history table: `ProcessSettingsService`, `ProcessSettingsRepository`, `V40` |
| Errors | `api/ApiError.java`, `domain/FieldError.java`, `api/DomainErrorHandler.java` (`InvalidInputError` 400, `ConflictError` 409, `NotFoundError` 404, `ForbiddenError` 403) |
| Audit | `@AuditedAs`, `AuditAction`, `AuditEntities`, `WriteEndpointAuditCoverageTest`; `deedpoll_audit_event.action` is `varchar(64)` |
| jsonb over JDBC | `repository/CitizenApplicationRepository.java` (text in and out with `?::jsonb`; do **not** copy its line-94 `SELECT + " WHERE …"`), `V57` |
| Seeding | `V69` (an idempotent seed with a rollback note), `V40` (seed rows at revision 0, attribution null iff revision 0), `SupportingDocumentTypeSeedTest` |
| OpenAPI | `OpenAPIPublisherTest` (`CASEWORKER_PATHS`, `JUDICIAL_PATHS`, the per-feature lists, the README's route count), `config/OpenAPIWriteBodies.java` (keyed bodies publish as `{}`, so every write body is described by hand from the domain's limit constants) |
| Tests | `AbstractPostgresContainerTest`, `CaseworkerMastersControllerTest` (StubIdam, the parameterised allow/deny roles, "forged bodies are still 403") |
| The seed source | `.context/deed-poll-admin/guidance-editing/shipped-guides.json` in the workspace (the 20 guides exported from admin `origin/master` on 2026-12-18): `slug`, `title`, `summary`, `blocks`. Copy it to `src/test/resources/guidance/shipped-guides.json` as the pinned source of the seed |
| The admin content model | admin `src/guidance/guide.ts` (`GuideBlock`, `contentProblems`, `FORBIDDEN_TEXT`). This plan must accept exactly the blocks it describes |

## Decisions (implement these, do not revisit)

1. **What is editable.** The title, the summary, and the ordered blocks: add, change, remove and reorder. The access
   rule (who may read a guide), its contexts (which pages link to it), its order, its process stage and its AAT-only
   marks stay in admin's code. No route creates or retires a guide: the 20 seeded slugs are the whole set, and an
   unknown slug is 404 on every route.
2. **Block kinds**, matching admin's `GuideBlock` exactly:
   - `heading` `{text}`;
   - `paragraph` `{text}`;
   - `callout` `{variant: "inset" | "warning", text}`;
   - `list` `{items[]}`;
   - `steps` `{items[]}`;
   - `table` `{caption?, head[], rows[][]}`, where every row has as many cells as `head`.

   Every block also carries an `id` (decision 6) and, read-only, an optional `availability: "aat-only"`.
3. **Readers.**
   - `GET /caseworker/guidance` and `GET /judicial/guidance` list every guide's published `slug`, `title`, `summary`,
     `version` and `publishedAt`.
   - `GET /caseworker/guidance/{slug}` and `GET /judicial/guidance/{slug}` return one published guide: those fields
     plus `blocks`.
   - Any user in the area may call them (`requireAnyRole` on the area's roles). Which guide a person may read stays
     admin's rule (decision 1). Guide text is not case data, so api does not repeat that rule.
   - A draft is never visible on a reader route.
   - Two routes because `ANY_AUTHENTICATED_PATHS` stays `/me` only *(plan default)*.
4. **`EDIT_GUIDANCE`.**
   - Add it to `Capability` after `DELETE_APPLICATION`, and grant it to the Team leader, so the Delivery Manager
     inherits it.
   - Not to `LEGACY_ADMIN`: that set is frozen *(plan default)*.
   - Not to a Master or a caseworker.
   - Every edit route calls `require(EDIT_GUIDANCE)` first, before reading its body.
   - No new IDAM or AM role.
5. **Edit routes** (all under `/caseworker/guidance`, all `EDIT_GUIDANCE`):
   - `GET /caseworker/guidance/library`: every guide with its published content, and its draft (content,
     `revision`, `updatedAt`, `updatedByName`) or `null`. Admin searches and groups this. api does no search
     *(plan default: 20 guides, about 40 KB)*. Register `library` so it never resolves as a slug.
   - `POST /caseworker/guidance/{slug}/draft`: starts the draft as a copy of the published version (201). Answers 409
     if one exists.
   - `PUT /caseworker/guidance/{slug}/draft`: the body is `{revision, title, summary, blocks}` and replaces the draft's
     content whole. It answers 409 on a stale revision (decision 8), and 404 if there is no draft.
   - `DELETE /caseworker/guidance/{slug}/draft?revision=N`: discards the draft. 409 if stale.
   - `POST /caseworker/guidance/{slug}/draft/publish`: the body is `{revision}`. It makes the draft version N+1 and
     deletes the draft. 409 if stale.
     - A draft equal to the published version (title, summary, and blocks compared without ids) is refused with 400:
       "The draft is the same as the published guide." *(plan default)*.
   - `GET /caseworker/guidance/{slug}/versions`: newest first, giving `version`, `publishedAt`, `publishedByName` and
     `restoredFrom`.
   - `GET /caseworker/guidance/{slug}/versions/{version}`: one version's content.
   - `POST /caseworker/guidance/{slug}/versions/{version}/restore`: the body is `{revision}`, where `revision` is the
     current draft's revision or `null` when there is none. It makes the draft a copy of that version and remembers
     `restoredFrom`, which is published with the next version. A mismatch is 409.

     Restore never publishes, and restoring the published version is allowed (it discards the draft's changes).
6. **Block ids and AAT-only marks** *(plan default; it is what makes decision 1 enforceable)*.
   - Every block has a server-assigned UUID `id`. The seed assigns them, and they are carried into every draft and
     version.
   - In a `PUT` body, a block with an `id` must be one of the current draft's blocks (otherwise 400 on
     `blocks[i].id`). A block without one is new and gets a fresh id. An id may appear only once.
   - `availability` is never accepted in a body: 400 on `blocks[i].availability`. A kept block keeps its stored
     availability wherever it moves, and a new block has none.
   - api never filters AAT-only blocks. Admin does, because only admin knows the environment allowlist.
7. **Text rules and limits.**
   - Every string is normalised as V69 does (CRLF or a lone CR counts once) and trimmed. After trimming, none may be
     blank.
   - Each string is refused if it contains `@`, or `http` (case-insensitive), or `[CONFIRM]` (case-insensitive). The
     same rules are in admin's `FORBIDDEN_TEXT`.
   - One `FieldError` per offending string, on its path (`title`, `summary`, `blocks[3].text`,
     `blocks[5].items[1]`, `blocks[7].rows[2][0]`, `blocks[7].caption`, `blocks[7].head[1]`). The message names the
     rule ("must not contain an @", "must not contain a link", "must not contain [CONFIRM]").
   - Limits, as `public static final int` constants on the domain class, also used by `OpenAPIWriteBodies` *(plan
     default; today's largest values are in brackets)*:

     | Field | Limit |
     |---|---|
     | `title` | at most 150 characters [113] |
     | `summary` | at most 300 characters [113] |
     | `text` | at most 2,000 characters [641] |
     | `caption` | at most 200 characters |
     | Each item or cell | at most 500 characters |
     | Blocks per guide | 1 to 60 [14] |
     | Items per list or steps | 1 to 30 [12] |
     | Columns | 1 to 6 [3] |
     | Rows | 1 to 30 [8] |

   - An unknown key at any level is 400 on its path. An unknown `kind` or `variant` is 400.
   - A row with the wrong cell count is 400 on `blocks[i].rows[j]`.
   - Never put the text itself in an error, a log line or a test name.
8. **The clash check.**
   - The draft has an integer `revision`, starting at 0 when the draft is created and incremented on every save,
     checked under `SELECT … FOR UPDATE` as Masters does.
   - The stale check comes before the no-op check. A save identical to the draft returns it unchanged, with no new
     revision and no audit entry.
   - The 409 message: "This draft has changed since you opened it. Reload the guide before saving."
   - Publish, discard and restore check the same revision.
9. **Attribution.**
   - The draft records `updated_at`, `updated_by_id` and `updated_by_name`.
   - Each version records `published_at`, `published_by_id` and `published_by_name`.
   - Responses publish the **name only, never the subject** (the Masters precedent).
   - The seeded version 1 of each guide has null attribution, and the CHECK is "attribution null iff version = 1"
     (only the seed writes version 1). Responses show `publishedByName: null` for it, which admin renders as
     "Original guidance".
10. **Versions are append-only.** A trigger refuses UPDATE and DELETE on the version table, as on
    `deedpoll_audit_event`.
11. **Audit.**
    - Add `AuditEntities.GUIDE`, keyed by slug, and the actions `GUIDE_DRAFT_STARTED`, `GUIDE_DRAFT_CHANGED`,
      `GUIDE_DRAFT_DISCARDED`, `GUIDE_PUBLISHED` and `GUIDE_RESTORED`.
    - Record field names only (`title`, `summary`, `blocks`), never values.
    - Every write route carries `@AuditedAs`.
12. **No rate-limit bucket** *(plan default)*, as other settings writes.

## The schema *(plan default; the migration takes the next free V-number when written)*

Snake_case, unquoted, `deedpoll_`-prefixed, as V42:

- **`deedpoll_guide`:** `slug` varchar(80) primary key (CHECK on the slug pattern `^[a-z0-9]+(-[a-z0-9]+)*$`) and
  `published_version` integer not null.
- **`deedpoll_guide_version`:**
  - `slug` (references `deedpoll_guide`) and `version` integer, with the primary key (`slug`, `version`);
  - `title` text and `summary` text, with CHECKs on the limits;
  - `blocks` jsonb not null;
  - `restored_from` integer null;
  - `published_at`, `published_by_id` and `published_by_name`, with the attribution CHECK of decision 9;
  - the append-only trigger.
- **`deedpoll_guide_draft`:**
  - `slug` primary key, referencing `deedpoll_guide`;
  - `title`, `summary` and `blocks` jsonb;
  - `revision` integer not null default 0 check (`revision >= 0`);
  - `restored_from`;
  - `updated_at`, `updated_by_id` and `updated_by_name`, all not null.
- **The seed** inserts the 20 guides and their version 1. Generate it from
  `src/test/resources/guidance/shipped-guides.json`:
  - Give every block a fixed UUIDv5 id, in V47's namespace, over `guide:<slug>:block:<index>`.
  - Write the blocks as jsonb literals.
  - Make it idempotent (`ON CONFLICT DO NOTHING`).
  - End with a rollback note (drop the three tables; nothing else references them).

## Constraints

- **Run Gradle in the foreground only, never in the background**, with a 600000 ms timeout, one command at a time,
  under `flock /tmp/sonar-full-suite.lock`. Before starting one, check `pgrep -f 'gradlew|GradleWorkerMain'` and wait if
  another build is running. If a build outlives the cap, stop and record it; never start a second.
- **Never edit a committed Flyway migration.** Never edit a V-file once its preview has deployed (an api preview
  migrates AAT's database). Take the next free V-number only when the migration is written.
- **No concatenated SQL anywhere**, not even placeholder-only concatenation (Sonar S2077 fails the gate). Use
  compile-time constants or text blocks with `?` binds, one constant per variant.
- `StaffAccessRulesTest`'s `ANY_AUTHENTICATED_PATHS` stays `/me` only, and every new route sits in an area.
- No live CCD, CDAM, IDAM or Notify calls in any test: StubIdam and the existing stubs only.
- Never edit `src/test/resources/reference/`.
- Guide text in tests is the seed's or synthetic. Never a staff member's name or email.
- A container or Testcontainers timeout is an environment failure: re-run once, then record it rather than changing
  tests.
- If a validation command is red on the untouched base, stop and record it; do not fix unrelated failures.

## Development Approach

- One task at a time, in order. Commit after each, with a message naming it.
- Tests first for every rule.
- Postgres-backed tests for the migration's CHECKs, the trigger and the seed.
- Full-context controller tests for every route's allow/deny and every refusal.

## Validation Commands

Run from this repository root, in the foreground, one at a time. They must be green after every task.

```bash
JAVA_TOOL_OPTIONS=-XX:UseSVE=0 TESTCONTAINERS_RYUK_DISABLED=true flock /tmp/sonar-full-suite.lock ./gradlew build -I /Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/no-checkstyle.gradle --console=plain --no-watch-fs
/Users/steve.newman/Documents/GitHub/deed-poll-admin-workspace/cft-workspace/.context/scripts/checkstyle.sh .
git diff --check
```

`checkstyle.sh` must print `checkstyle: OK`. In a fresh worktree run `./gradlew writeCheckstyleConfig` once first.

## Implementation Steps

### Task 1: The capability
- [x] Decision 4: `EDIT_GUIDANCE` in `Capability`, granted to the Team leader (so the Delivery Manager), not to
  `LEGACY_ADMIN`, a Master or a caseworker.
- [x] Tests:
  - `RoleCapabilitiesTest`'s per-role sets and deltas.
  - `GET /me` lists it for a Team leader and a Delivery Manager, and not for anyone else.

### Task 2: The schema and the seed
- [x] Copy the seed source to `src/test/resources/guidance/shipped-guides.json`. Write the migration (the schema
  section, decisions 9 and 10) with the seed generated from that file.
- [x] Tests:
  - The seed equals the JSON, ignoring ids: 20 guides, `published_version` 1, null attribution.
  - The block ids are the UUIDv5 values and unique.
  - Each CHECK refuses its bad value.
  - The trigger refuses UPDATE and DELETE on a version.
  - Re-running the seed inserts nothing.

### Task 3: The content rules
- [x] A domain class (in `domain/guidance/`) that parses and validates a keyed body into a guide's content:
  decisions 2, 6 and 7, with the limit constants. Also the equality used by decision 5's "same as published".
- [x] Tests:
  - Every block kind accepted.
  - Each limit at and over its bound.
  - Each text rule on every kind of path.
  - Unknown keys, kinds and variants.
  - The table cell count.
  - Ids: a kept id keeps its availability wherever it moves, an unknown id is refused, a repeated id is refused, a new
    block gets a fresh id, and `availability` in a body is refused.
  - CRLF counts once. Trimming. Blank after trimming.
  - No error carries the text.

### Task 4: Readers
- [x] Decision 3: the four reader routes, with response records, `@Operation` and OpenAPI.
- [x] Tests:
  - Allow and deny per role on both areas (a judge on `/caseworker/guidance` and a caseworker on `/judicial/guidance`
    are refused, as `StaffAccessRulesTest` expects).
  - The published content is served, and never a draft.
  - An unknown slug is 404.

### Task 5: The draft, publish and discard
- [ ] Decisions 5, 8, 9 and 11: library, start, save, discard and publish, with `@AuditedAs` and the write bodies in
  `OpenAPIWriteBodies`.
- [ ] Tests:
  - Every route refuses a caller without `EDIT_GUIDANCE`, including with a forged body.
  - Start twice is 409.
  - Save with a stale revision is 409, and so is a stale publish or discard.
  - The stale check comes before the no-op.
  - A no-op save is unchanged, with no audit entry.
  - Publish makes N+1, deletes the draft and changes what readers see.
  - Publishing a draft equal to published is 400.
  - The library shows the draft with the name only.
  - One audit entry per write, with field names only.

### Task 6: Versions and restore
- [ ] Decisions 5 and 9: list, read and restore.
- [ ] Tests:
  - Restore with no draft (`revision: null`) and over a draft (the current revision).
  - A stale restore is 409.
  - An unknown version is 404.
  - `restoredFrom` is published with the next version.
  - Version 1's `publishedByName` is null.
  - Restore never changes what readers see.

### Task 7: OpenAPI and docs
- [ ] `OpenAPIPublisherTest`: a `GUIDANCE_PATHS` list, the operationIds, "no subject" on every response, and the
  README's route count.
- [ ] `docs/GUIDANCE.md`: the model, the routes, the rules, the clash check and admin's half.
- [ ] `CLAUDE.md`: a short section pointing to it, including "the 20 slugs are the whole set" and "AAT-only is
  admin's filter".
- [ ] Move this plan to `docs/plans/completed/`.

## Success criteria

- A Team leader or Delivery Manager can start, change, discard and publish a draft of any of the 20 guides, and
  restore any version as a draft, through these routes alone.
- Nobody else can do any of it.
- Every staff member and Master can read the published guides on their area's routes, and no draft is ever visible
  there.
- Today's 20 guides are version 1, unchanged.
- Every validation command is green.
