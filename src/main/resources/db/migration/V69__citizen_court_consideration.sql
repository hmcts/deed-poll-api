-- Plan 20261217-citizen-court-consideration (Steve, 2026-12-17): the online journey asks "Is there anything you want
-- the court to consider?". Decisions 3 and 5.
--
-- 1. The answer, on the case, written only by citizen submit. NULL means never asked (a staff-created case, or an
--    online case submitted before web asked); the empty array means asked, and nothing to consider ("No, there is
--    nothing else"); otherwise the ticked reasons, each the name of the ReferralReason member it stands for.
ALTER TABLE "deedpoll_deedpoll" ADD COLUMN "citizenConsiderations" varchar(32)[];
ALTER TABLE "deedpoll_deedpoll" ADD COLUMN "citizenConsiderationDetails" text;

ALTER TABLE "deedpoll_deedpoll" ADD CONSTRAINT deedpoll_deedpoll_citizen_considerations_check
    CHECK ("citizenConsiderations" <@ ARRAY['NonPublication', 'DomesticAbuse', 'SeparatedOrEstranged',
                                            'DeclarantRequirementsNotMet', 'Other']::varchar(32)[]
           AND array_position("citizenConsiderations", NULL) IS NULL);

-- 2. "Tell us more": only beside at least one reason, 1 to 1,000 characters with a CRLF or a lone CR counted once,
--    as submit measures it. coalesce, because cardinality(NULL) is NULL and a NULL CHECK passes.
ALTER TABLE "deedpoll_deedpoll" ADD CONSTRAINT deedpoll_deedpoll_citizen_consideration_details_check
    CHECK ("citizenConsiderationDetails" IS NULL
           OR (coalesce(cardinality("citizenConsiderations"), 0) > 0
               AND char_length(regexp_replace("citizenConsiderationDetails", E'\r\n?', E'\n', 'g'))
                   BETWEEN 1 AND 1000));

-- 3. The fourth upload page's document type, keyed on the name as V39's and V66's are, with a fixed id (V47's UUIDv5
--    URL namespace) so every environment that inserts it gives it the same one. Empty lists mean any case type and
--    any marital status.
INSERT INTO "deedpoll_supportingdocumenttype" ("id", "name", "applicableMaritalStatuses", "applicableTypes")
SELECT '052f5cf9-2a97-50d6-b868-26956c12dfdf', 'Evidence for a request to the court',
       ARRAY[]::integer[], ARRAY[]::integer[]
 WHERE NOT EXISTS (SELECT 1 FROM "deedpoll_supportingdocumenttype"
                    WHERE "name" = 'Evidence for a request to the court')
ON CONFLICT ("id") DO NOTHING;

-- 4. The fourth evidence field, courtconsiderationdocuments_multiupload_1 (V67's pattern). V66's shape CHECK and
--    trigger do not name a field.
ALTER TABLE deedpoll_ownedstage DROP CONSTRAINT deedpoll_ownedstage_field_check;
ALTER TABLE deedpoll_ownedstage ADD CONSTRAINT deedpoll_ownedstage_field_check
    CHECK (field IN ('ajuploadsupporting_multiupload_1', 'consentlettertolodgeonbehalfofanadult_multiupload_1',
                     'minorsconsentletter_multiupload_1', 'courtconsiderationdocuments_multiupload_1'));

-- Rolling back the application below this version: the old code never writes either column or the fourth field name,
-- so the columns, the type and the wider CHECK can stay. Hibernate validates only the columns an entity maps, so the
-- old entity is unaffected. The old code reads the new type like any other: a caseworker may file under it.
-- One prerequisite: the old EvidenceField does not know courtconsiderationdocuments_multiupload_1, and OwnedStaging
-- resolves a stage's field with orElseThrow, so a citizen draft holding a Staged file on it would answer 500 on its
-- document list and removal. Before rolling back where staging is enabled, find such stages
-- (SELECT count(*) FROM deedpoll_ownedstage WHERE field = 'courtconsiderationdocuments_multiupload_1'
--  AND state = 'Staged') and roll back only when there are none, or accept those drafts' document pages failing
-- until the stages expire with their drafts. Never delete the rows by hand: they own the citizen's files.
