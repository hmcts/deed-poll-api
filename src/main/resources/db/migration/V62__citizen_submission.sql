-- A citizen's submitted application (plan 20261207-citizen-submit-and-confirmation, decisions 3, 9 and 16): the record
-- that a draft became a case, with the payment that paid for it. It is the draft-to-case link, kept apart from the
-- draft so that the draft's expiry and cleanup can never lose it, and so that application deletion (the case's
-- ON DELETE CASCADE) removes it with the case.
--
-- One payment, one case: payment_reference is unique, so two drafts presenting one payment cannot both become cases.
-- The row's existence is the case's origin: a case with a row here was submitted online and paid, and nothing a
-- caseworker patches can say otherwise. Nothing here is the citizen's answers; owner_uid scopes every read.
CREATE TABLE deedpoll_citizen_submission (
    draft_id uuid PRIMARY KEY,
    owner_uid text NOT NULL CHECK (length(owner_uid) BETWEEN 1 AND 255),
    deed_poll_id text NOT NULL UNIQUE REFERENCES "deedpoll_deedpoll" ("id") ON DELETE CASCADE,
    reference text NOT NULL,
    origin text NOT NULL DEFAULT 'Online' CHECK (origin = 'Online'),
    payment_reference text NOT NULL UNIQUE CHECK (length(payment_reference) BETWEEN 1 AND 255),
    payment_amount_pence bigint NOT NULL CHECK (payment_amount_pence >= 0),
    payment_currency text NOT NULL CHECK (payment_currency = 'GBP'),
    payment_taken_at timestamptz NOT NULL,
    payment_stand_in boolean NOT NULL,
    submitted_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX deedpoll_citizen_submission_owner_idx ON deedpoll_citizen_submission (owner_uid);

-- A submitted draft is hidden from the citizen's reads and writes but left to expire as any draft does.
ALTER TABLE deedpoll_citizen_application ADD COLUMN submitted_at timestamptz;
