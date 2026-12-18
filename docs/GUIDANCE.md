# Staff guidance

The staff guidance (the job cards) is 20 guides that admin used to ship as typed English data in
`src/guidance/content/`. Steve decided on 2026-12-18 that Team leaders and Delivery Managers edit them themselves in
admin. Admin has no database, so the content lives here. The plan is
[docs/plans/completed/20261218-guidance-editing.md](plans/completed/20261218-guidance-editing.md).

**Deploy order: this api first.** Nothing calls these routes until admin ships its half. Until then readers see the
guides admin ships as code.

## The model

Three tables (V70), snake_case, as V42:

- **`deedpoll_guide`**: one row per guide, `slug` (the primary key, `^[a-z0-9]+(-[a-z0-9]+)*$`) and
  `published_version`. **The 20 seeded slugs are the whole set.** No route creates or retires a guide, and an unknown
  slug is 404 on every route. A new guide needs a migration and admin's code (its access rule, contexts, order and
  stage).
- **`deedpoll_guide_version`**: every published version, keyed (`slug`, `version`), with `title`, `summary`,
  `blocks` (jsonb), `restored_from` and the attribution `published_at`, `published_by_id` and `published_by_name`.
  **Append-only:** a trigger refuses UPDATE and DELETE, and another refuses TRUNCATE. Version 1 is the seed, and the
  CHECK is "attribution null if and only if version = 1". Readers show its `publishedByName: null` as "Original
  guidance".
- **`deedpoll_guide_draft`**: at most one draft per guide, with `title`, `summary`, `blocks`, `revision` (0 on start),
  `restored_from` and `updated_at`, `updated_by_id` and `updated_by_name`.

The seed is generated from `src/test/resources/guidance/shipped-guides.json`, which is pinned (the 20 guides exported
from admin's `origin/master` on 2026-12-18). Every block has a fixed UUIDv5 id in V47's namespace over
`guide:<slug>:block:<index>`. The seed is idempotent, and V70 ends with its rollback note: drop the three tables.

### What is editable

The title, the summary and the ordered blocks: add, change, remove and reorder. These stay in admin's code: who may
read a guide, which pages link to it (its contexts), its order, its process stage and which blocks show only in AAT.

### Blocks

Exactly admin's `GuideBlock` (`src/guidance/guide.ts`):

| `kind` | Keys |
|---|---|
| `heading` | `text` |
| `paragraph` | `text` |
| `callout` | `variant` (`inset` or `warning`), `text` |
| `list` | `items[]` |
| `steps` | `items[]` |
| `table` | `caption` (optional), `head[]`, `rows[][]`, each row as many cells as `head` |

Every block also has an `id`, assigned by the server, and, read-only, an optional `availability: "aat-only"`.

- **Ids.** In a save, a block with an `id` must be one of the current draft's blocks (otherwise 400 on
  `blocks[i].id`), and an id may appear only once. A block without one is new and gets a fresh UUID.
- **AAT-only is admin's filter.** `availability` is never accepted in a body (400 on `blocks[i].availability`). A kept
  block keeps its stored mark wherever it moves, and a new block has none. The api never filters AAT-only blocks:
  only admin knows the environment allowlist.

## The routes

Twelve operations across ten paths. `OpenAPIPublisherTest` counts them apart from both areas as `GUIDANCE_PATHS`.

### Readers: anyone in the area

| Method | Path | operationId |
|---|---|---|
| GET | `/caseworker/guidance` | `listGuides` |
| GET | `/caseworker/guidance/{slug}` | `getGuide` |
| GET | `/judicial/guidance` | `listJudicialGuides` |
| GET | `/judicial/guidance/{slug}` | `getJudicialGuide` |

The list gives each published guide's `slug`, `title`, `summary`, `version` and `publishedAt`. One guide adds
`blocks`. A draft is never visible here. There are two routes, one per area, because `ANY_AUTHENTICATED_PATHS` stays
`/me` only. The judicial DTOs are their own (`JudicialGuide…`), as the ArchUnit rule requires. Which guide a person
may read stays admin's rule: guide text is not case data, so the api does not repeat it.

### Editors: `EDIT_GUIDANCE`

`EDIT_GUIDANCE` is granted to the Team leader, so the Delivery Manager inherits it. It is not granted to the deprecated
admin role (a frozen set), a caseworker or a Master. Every route checks it first, before its body is read: the save, publish and restore bodies are not bound with `@RequestBody` but read after the check (`BoundedJsonBodies`, as the application deletion request), so a caller without it is 403 whatever they send. An editor's body is read up to 1 MiB (413 beyond) and only as `application/json` (415 otherwise); unparseable JSON is 400.

| Method | Path | operationId | What it does |
|---|---|---|---|
| GET | `/caseworker/guidance/library` | `getGuidanceLibrary` | Every guide's published content and its draft (content, `revision`, `updatedAt`, `updatedByName`) or `null`. There is no search: admin searches and groups the library (20 guides, about 40 KB) |
| POST | `/caseworker/guidance/{slug}/draft` | `startGuideDraft` | Starts the draft as a copy of the published version, ids included (201). 409 if one exists |
| PUT | `/caseworker/guidance/{slug}/draft` | `saveGuideDraft` | `{revision, title, summary, blocks}` replaces the draft's content whole. 404 if there is no draft |
| DELETE | `/caseworker/guidance/{slug}/draft?revision=N` | `discardGuideDraft` | Discards the draft |
| POST | `/caseworker/guidance/{slug}/draft/publish` | `publishGuideDraft` | `{revision}`: the draft becomes version N+1, carries its `restoredFrom`, and is deleted |
| GET | `/caseworker/guidance/{slug}/versions` | `listGuideVersions` | Newest first: `version`, `publishedAt`, `publishedByName`, `restoredFrom` |
| GET | `/caseworker/guidance/{slug}/versions/{version}` | `getGuideVersion` | One version's content. An unknown version is 404 |
| POST | `/caseworker/guidance/{slug}/versions/{version}/restore` | `restoreGuideVersion` | `{revision}`, the draft's or `null` when there is none: makes the draft a copy of that version and remembers `restoredFrom` |

- `library` is a path of its own, so it never resolves as a slug.
- **Restore never publishes.** Readers see nothing change until somebody publishes. Restoring the published version
  is allowed: it discards the draft's changes.
- **Publish refuses a draft equal to the published version** with 400 "The draft is the same as the published
  guide." The title, the summary and the blocks are compared without their ids.
- **Names only.** Responses carry `updatedByName` and `publishedByName`, never a subject (the Masters precedent).
  `OpenAPIPublisherTest` refuses any guidance schema property naming a subject or an id of a person.

## The rules (`domain/guidance/GuideContentRules`)

- Every string is normalised as V69 does (CRLF or a lone CR counts once) and trimmed. After trimming, none may be
  blank.
- Each string is refused if it contains `@`, `http` (case-insensitive) or `[CONFIRM]` (case-insensitive). These are
  admin's `FORBIDDEN_TEXT` rules too, so change both together.
- An unknown key at any level, an unknown `kind` and an unknown `variant` are each 400 on their path. So is a row with
  the wrong number of cells, on `blocks[i].rows[j]`.
- Each offending string is one `FieldError` on its path (`title`, `blocks[3].text`, `blocks[5].items[1]`,
  `blocks[7].rows[2][0]`, `blocks[7].caption`, `blocks[7].head[1]`). The message names the rule, never the value.
  **The text itself is never put in an error, a log line or a test name.**

The limits are `public static final int` constants on `GuideContentRules`, and `OpenAPIWriteBodies` publishes the
same constants (a keyed body would otherwise publish as `{}`):

| Field | Limit |
|---|---|
| `title` | at most 150 characters |
| `summary` | at most 300 characters |
| `text` | at most 2,000 characters |
| `caption` | at most 200 characters |
| Each item or cell | at most 500 characters |
| Blocks per guide | 1 to 60 |
| Items per list or steps | 1 to 30 |
| Columns | 1 to 6 |
| Rows | 1 to 30 |

## The clash check

Two editors can open the same draft, so every write after start names the `revision` it read.

- The draft's `revision` starts at 0 and goes up by one on every save that changes something. It is checked with the
  guide and the draft locked `FOR UPDATE`, as Masters does.
- **The stale check comes before the no-op check.** A stale save is 409 even when it would change nothing. A save
  identical to the draft returns the draft unchanged, with no new revision and no audit entry.
- The 409 is "This draft has changed since you opened it. Reload the guide before saving."
- Publish, discard and restore check the same revision. Restore takes `null` when there is no draft, and a draft that
  appeared meanwhile makes that the same 409.
- A revision that is not a whole number of 0 or more is 400 on `revision`.

## Audit

The audit entity is `AuditEntities.GUIDE`, keyed by slug. The actions are `GUIDE_DRAFT_STARTED`,
`GUIDE_DRAFT_CHANGED`, `GUIDE_DRAFT_DISCARDED`, `GUIDE_PUBLISHED` and `GUIDE_RESTORED`, one entry per write. An entry
holds field names only (`title`, `summary`, `blocks`), never values: no case owns a guide, so a value could never be
disposed with one. The versions table is the content's history.

There is no rate-limit bucket, as with the other settings writes.

## Admin's half (its own later plan)

Admin does everything a person sees:

- the library, grouped by process stage, and its search;
- the block-by-block editor and its preview;
- the comparison of two versions;
- the switch of the reader pages from the shipped data to these routes, filtering AAT-only blocks by its environment
  allowlist and applying each guide's access rule.

Admin must refresh its copied OpenAPI spec for these routes.
