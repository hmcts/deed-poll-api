-- Whether the Master who most recently directed a case asked for changes to the standard Gazette publication,
-- as a column the case list, the Gazette ready list and a saved query can show and filter.
--
-- V54 was the next free number after V53 when this was written, confirmed by listing
-- src/main/resources/db/migration. Nothing committed is touched.
--
-- WHY A COLUMN ON THE CASE, when the answer is in "deedpoll_referral": V9's and V17's argument, unchanged. The
-- case list reads columns of "deedpoll_deedpoll" and nothing else, and reading referrals once per row is one
-- query per row of the list.
--
-- WHAT IT HOLDS: true exactly when the case's LATEST DIRECTED LIVE REFERRAL has "changesToStandardPublication"
-- = true, and false otherwise: no directed referral, an answer of No, or an unanswered one (a rejection takes
-- no answer: api#290). Directed means 'Decided' or 'Closed'; latest is the greatest "decisionDate" (a NULL one
-- is older than any dated one), ties broken by the greater referral id. PublicationDirection.of is the same
-- rule in Java, and PublicationDirectionBackfillTest holds the two together; admin's buildDirectionNotice
-- applies it to live referrals as well. Never NULL: false is a real answer.
--
-- KEPT IN STEP by a recompute from the referral table in every transaction that writes a referral
-- (ReferralService.refreshPublicationDirection), never by a push.
--
-- BACKFILLED here, in the same statement that adds it, because unlike V9 and V17 existing cases do have an
-- answer: V41 stored every Master's answer already, and a case directed before this migration must read true.
-- The column defaults to false, so only the true cases are written. A case a deletion request names is skipped
-- (DeletionFenceSql's predicate, repeated in SQL): V49's deferred trigger would refuse the UPDATE of a fenced
-- case at commit and fail the whole migration, and a fenced case is gone to every reader, so its value does
-- not matter. The column is added first, because an ALTER TABLE after an UPDATE in one transaction fails on
-- the pending trigger events.
--
-- Mixed case for the reason V6, V9 and V17 give.
ALTER TABLE "deedpoll_deedpoll"
    ADD COLUMN "publicationChangesDirected" boolean NOT NULL DEFAULT false;

UPDATE "deedpoll_deedpoll" d
   SET "publicationChangesDirected" = true
  FROM (SELECT DISTINCT ON ("deedPollId") "deedPollId", "changesToStandardPublication"
          FROM "deedpoll_referral"
         WHERE "state" IN ('Decided', 'Closed')
         ORDER BY "deedPollId", "decisionDate" DESC NULLS LAST, "id" DESC) latest
 WHERE latest."deedPollId" = d."id"
   AND latest."changesToStandardPublication" IS TRUE
   AND NOT EXISTS (SELECT 1 FROM deedpoll_deletion_request fence WHERE fence.case_id = d.id);
