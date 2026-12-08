-- The confirmation email a citizen is owed once their application is a case (plan 20261207, Task 4, decision 15a).
--
-- Its own ledger, beside deedpoll_master_email and for the same reason: deedpoll_notification holds a case's
-- correspondence, which the Email tab lists and which the sender resolves only through EmailTemplate, and this email is
-- neither. The case outbox's delivery rules are copied (an owner and a lease, Sending committed before the one Notify
-- call, an unknown outcome never resent: ADR-0007), none of its tables.
--
-- One row per case, so a replayed submit or a second pod writes no second email. The row holds no address, name or
-- reference: the sender reads them from the case at send time, and the row goes with the case (ON DELETE CASCADE).
-- Skipped: the template was unprovisioned when the row was written, so provisioning it later never sends a backlog.
CREATE TABLE deedpoll_citizen_confirmation (
    id uuid PRIMARY KEY,
    deed_poll_id text NOT NULL UNIQUE REFERENCES "deedpoll_deedpoll" ("id") ON DELETE CASCADE,
    state varchar(16) NOT NULL CHECK (state IN ('Pending', 'Sending', 'Sent', 'Failed', 'Skipped')),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    owner uuid,
    lease_until timestamp,
    next_attempt_at timestamp,
    send_started_at timestamp,
    notify_id uuid,
    failure varchar(32),
    created_at timestamp NOT NULL,
    settled_at timestamp,
    CONSTRAINT deedpoll_citizen_confirmation_claim_check CHECK ((owner IS NULL) = (lease_until IS NULL))
);
CREATE INDEX deedpoll_citizen_confirmation_pending_idx ON deedpoll_citizen_confirmation (created_at)
    WHERE state = 'Pending';
