-- A citizen's GOV.UK Pay payments (plan 20261208-govuk-pay-gateway, decisions 3 to 6 and 9): one row per payment
-- this service asked GOV.UK Pay to create for a draft, bound to the citizen (owner_uid) and the draft (draft_id).
--
-- There is deliberately no foreign key to the draft: money taken must never lose its record, so a draft deleted by its
-- citizen, by expiry or by application deletion leaves its payments here. Nothing here is an answer, a name or an
-- email; the reference is a random value this service generated, and is what GOV.UK Pay holds.
--
-- A row is written as a claim ('creating', no GOV.UK Pay id) and committed before GOV.UK Pay is called, so that at
-- most one create per draft is ever in flight (the partial unique index); the create's answer then binds the id. A
-- claim whose create failed is 'not_created'. Every other status is GOV.UK Pay's state.status as last seen, which is
-- a convenience only and never evidence of payment: the gate asks GOV.UK Pay itself. amount_pence is the fee frozen
-- when the payment was started.
CREATE TABLE deedpoll_citizen_payment (
    id uuid PRIMARY KEY,
    owner_uid text NOT NULL CHECK (length(owner_uid) BETWEEN 1 AND 255),
    draft_id uuid NOT NULL,
    reference text NOT NULL UNIQUE CHECK (length(reference) BETWEEN 1 AND 255),
    govuk_payment_id text UNIQUE CHECK (length(govuk_payment_id) BETWEEN 1 AND 255),
    amount_pence integer NOT NULL CHECK (amount_pence BETWEEN 1 AND 100000),
    status text NOT NULL CHECK (status IN ('creating', 'not_created', 'created', 'started', 'submitted',
                                           'capturable', 'success', 'failed', 'cancelled', 'error', 'unknown')),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK ((status IN ('creating', 'not_created')) = (govuk_payment_id IS NULL))
);
CREATE INDEX deedpoll_citizen_payment_draft_idx ON deedpoll_citizen_payment (draft_id, owner_uid, created_at);
CREATE UNIQUE INDEX deedpoll_citizen_payment_one_creating_idx ON deedpoll_citizen_payment (draft_id)
    WHERE status = 'creating';
