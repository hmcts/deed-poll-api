-- Citizens upload their evidence (plan 20261214-citizen-5a-api-evidence-uploads, decisions 2, 6, 7 and 9).
--
-- 1. A draft stage records which upload page it came from. The two journey field names are the only values, and only
--    a draft stage has one. It is evidence: the trigger below refuses to rewrite it.
ALTER TABLE deedpoll_ownedstage ADD COLUMN field text
    CONSTRAINT deedpoll_ownedstage_field_check
    CHECK (field IN ('ajuploadsupporting_multiupload_1', 'consentlettertolodgeonbehalfofanadult_multiupload_1'));
ALTER TABLE deedpoll_ownedstage ADD CONSTRAINT deedpoll_ownedstage_field_owner_check
    CHECK ("ownerKind" = 'DRAFT' OR field IS NULL);

-- 2. Queued: a submitted draft's file, bound to its case and document type and waiting for the attachment job. It has
--    no document row yet (promotion creates one), and never expires: only Staged rows are swept.
--    V29's state and shape CHECKs are replaced; every shape they allowed is still allowed.
ALTER TABLE deedpoll_ownedstage DROP CONSTRAINT deedpoll_ownedstage_state_check;
ALTER TABLE deedpoll_ownedstage DROP CONSTRAINT deedpoll_ownedstage_check1;
ALTER TABLE deedpoll_ownedstage ADD CONSTRAINT deedpoll_ownedstage_state_check
    CHECK (state IN ('Staged', 'Queued', 'Promoting', 'Consumed', 'Removed', 'Expired'));
ALTER TABLE deedpoll_ownedstage ADD CONSTRAINT deedpoll_ownedstage_shape_check
    CHECK ((state IN ('Staged', 'Removed', 'Expired') AND "caseId" IS NULL AND "documentId" IS NULL)
        OR (state = 'Queued' AND "ownerKind" = 'DRAFT' AND field IS NOT NULL AND "caseId" IS NOT NULL
            AND "documentId" IS NULL AND "documentTypeId" IS NOT NULL)
        OR (state IN ('Promoting', 'Consumed') AND "caseId" IS NOT NULL AND "documentId" IS NOT NULL
            AND "documentTypeId" IS NOT NULL));
-- The per-citizen byte limit counts a subject's draft stages.
CREATE INDEX deedpoll_ownedstage_draft_subject ON deedpoll_ownedstage (subject) WHERE "ownerKind" = 'DRAFT';

-- 3. The evidence trigger, with exactly two new moves: Staged to Queued and Queued to Promoting. A bound case or type
--    is never rewritten (Queued included), a document id once set is never rewritten, and the field joins the
--    immutable admission evidence. Every move V29 refused is still refused.
CREATE OR REPLACE FUNCTION deedpoll_preserve_stage_evidence() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (NEW.id, NEW."ownerKind", NEW."ownerId", NEW.subject, NEW."operationId", NEW."originalName",
        NEW."mimeType", NEW."sizeBytes", NEW.checksum, NEW."createdOn", NEW."expiresOn", NEW.field) IS DISTINCT FROM
       (OLD.id, OLD."ownerKind", OLD."ownerId", OLD.subject, OLD."operationId", OLD."originalName",
        OLD."mimeType", OLD."sizeBytes", OLD.checksum, OLD."createdOn", OLD."expiresOn", OLD.field)
       OR (OLD."caseId" IS NOT NULL AND
           (NEW."caseId", NEW."documentTypeId") IS DISTINCT FROM (OLD."caseId", OLD."documentTypeId"))
       OR (OLD."documentId" IS NOT NULL AND NEW."documentId" IS DISTINCT FROM OLD."documentId")
       OR NOT (NEW.state = OLD.state
           OR (OLD.state = 'Staged' AND NEW.state IN ('Queued', 'Promoting', 'Removed', 'Expired'))
           OR (OLD.state = 'Queued' AND NEW.state = 'Promoting')
           OR (OLD.state = 'Promoting' AND NEW.state = 'Consumed')) THEN
        RAISE EXCEPTION 'Staging evidence cannot be rewritten';
    END IF;
    RETURN NEW;
END;
$$;

-- 4. The queue: one row per queued file, by reference only (no file name, uid or bytes). It goes with its case, and
--    with its stage: application deletion's finalisation deletes the case's stages before the case row, and a
--    restricting reference would refuse that. A stage with retained bytes already refuses deletion admission.
CREATE TABLE deedpoll_citizen_evidence (
    id uuid PRIMARY KEY,
    stage_id text NOT NULL UNIQUE REFERENCES deedpoll_ownedstage (id) ON DELETE CASCADE,
    case_id text NOT NULL REFERENCES "deedpoll_deedpoll" ("id") ON DELETE CASCADE,
    state text NOT NULL DEFAULT 'Waiting'
        CHECK (state IN ('Waiting', 'Attaching', 'Attached', 'NeedsAttention')),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at timestamptz NOT NULL DEFAULT now(),
    lease_owner uuid,
    lease_expires_at timestamptz,
    outcome text CHECK (outcome ~ '^[A-Z][A-Z_]{0,63}$'),
    -- When the case note for this row's NeedsAttention was written; NULL while one is owed. The note and this stamp
    -- commit together, so a restart between the state change and the note cannot lose the note.
    noted_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK ((lease_owner IS NULL) = (lease_expires_at IS NULL)),
    CHECK ((state = 'Attaching') = (lease_owner IS NOT NULL))
);
CREATE INDEX deedpoll_citizen_evidence_due ON deedpoll_citizen_evidence (next_attempt_at)
    WHERE state IN ('Waiting', 'Attaching');
CREATE INDEX deedpoll_citizen_evidence_case ON deedpoll_citizen_evidence (case_id);
CREATE INDEX deedpoll_citizen_evidence_note_owed ON deedpoll_citizen_evidence (case_id)
    WHERE state = 'NeedsAttention' AND noted_at IS NULL;
CREATE CONSTRAINT TRIGGER deedpoll_deletion_fence AFTER INSERT OR UPDATE ON deedpoll_citizen_evidence
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION deedpoll_refuse_fenced_write('case_id');

-- 5. The consent letter's document type, keyed on the name as V39's are, with a fixed id so every environment that
--    inserts it gives it the same one. Empty lists mean any case type and any marital status.
INSERT INTO "deedpoll_supportingdocumenttype" ("id", "name", "applicableMaritalStatuses", "applicableTypes")
SELECT '6f0d2c1e-4b8a-5e37-9a51-3c2d7e8f9b40', 'Consent letter to lodge on behalf of an adult',
       ARRAY[]::integer[], ARRAY[]::integer[]
 WHERE NOT EXISTS (SELECT 1 FROM "deedpoll_supportingdocumenttype"
                    WHERE "name" = 'Consent letter to lodge on behalf of an adult')
ON CONFLICT ("id") DO NOTHING;

-- Rolling back the application below this version: the old code never writes a field or a Queued stage, so the
-- column, the new state and the queue can stay. Revert the trigger only after every Queued row is Consumed.
