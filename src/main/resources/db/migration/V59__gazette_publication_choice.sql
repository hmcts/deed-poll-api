-- What goes to the Gazette for a case: Publish, Do not publish, or Customise (plan 20261204-gazette-publication-choice).
--
-- V59 was the next free number after V58 when this was written, confirmed by listing
-- src/main/resources/db/migration and origin/master. Nothing committed is touched.
--
-- TWO COLUMNS AND NO BACKFILL. The choice itself is not stored: it is derived from the existing
-- "publishToLondonGazette" (false is Do not publish) and "gazetteCustomised" (true, with publish true, is Customise),
-- so every existing case already reads as it behaves today. "gazetteDetails" holds the option-set codes of the sheet
-- columns to publish when customised (GazetteColumn.code), empty otherwise, nullable and read as empty like "iShall".
--
-- BOTH ARE ADD COLUMN WITH A CONSTANT DEFAULT, so Postgres rewrites no row and this migration has no UPDATE. That is
-- deliberate: V49's deferred trigger refuses at commit an UPDATE of a case a deletion request names, and would fail
-- the whole migration (see V54, which had to skip fenced cases for that reason).
--
-- Mixed case for the reason V6, V9 and V17 give.
ALTER TABLE "deedpoll_deedpoll"
    ADD COLUMN "gazetteCustomised" boolean NOT NULL DEFAULT false,
    ADD COLUMN "gazetteDetails" integer[] DEFAULT ARRAY[]::integer[];
